package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.ai.PromptSecurityConstants;
import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryRequest;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryResponse;
import com.scnu.interview_guide.modules.knowledgebase.metrics.RagMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** 同步与流式 RAG：范围检索、片段提示词、生成答案与来源尾注；模型调用不占数据库事务。 */
@Slf4j
@Service
public class KnowledgeBaseQueryService {
    static final String NO_RESULT_RESPONSE = "抱歉，在选定的知识库中未检索到相关信息。请换一个更具体的关键词或补充上下文后再试。";
    private final ObjectProvider<KnowledgeBaseVectorService> vectorProvider;
    private final KnowledgeBaseListService listService;
    private final KnowledgeBasePersistenceService persistence;
    private final ChatClient chatClient;
    private final PromptSanitizer sanitizer;
    private final String systemPrompt;
    private final PromptTemplate userTemplate;
    private final PromptTemplate rewriteTemplate;
    private final KnowledgeBaseQueryProperties properties;
    private final RagMetrics metrics;
    private final EmbeddingAccess modelAccess;

    public KnowledgeBaseQueryService(ObjectProvider<KnowledgeBaseVectorService> vectorProvider,
            KnowledgeBaseListService listService, KnowledgeBasePersistenceService persistence,
            ChatClient chatClient, PromptSanitizer sanitizer, ResourceLoader resources,
            KnowledgeBaseQueryProperties properties, RagMetrics metrics, EmbeddingAccess modelAccess) throws IOException {
        this.vectorProvider = vectorProvider;
        this.listService = listService;
        this.persistence = persistence;
        this.chatClient = chatClient;
        this.sanitizer = sanitizer;
        this.properties = properties;
        this.metrics = metrics;
        this.modelAccess = modelAccess;
        this.systemPrompt = resources.getResource("classpath:prompts/knowledgebase-query-system.st")
                .getContentAsString(StandardCharsets.UTF_8) + PromptSecurityConstants.ANTI_INJECTION_INSTRUCTION;
        this.userTemplate = new PromptTemplate(resources.getResource("classpath:prompts/knowledgebase-query-user.st")
                .getContentAsString(StandardCharsets.UTF_8));
        this.rewriteTemplate = new PromptTemplate(resources.getResource("classpath:prompts/knowledgebase-query-rewrite.st")
                .getContentAsString(StandardCharsets.UTF_8));
    }

    /** 对选中的已完成文档提问，返回完整Markdown；无命中跳过答案生成，改写按开关执行。 */
    public QueryResponse queryKnowledgeBase(QueryRequest request) {
        long start = System.nanoTime();
        String result = "error";
        try {
            var context = prepare(request, List.of());
            String answer = NO_RESULT_RESPONSE;
            if (!context.documents().isEmpty()) {
                long generationStart = System.nanoTime();
                String generated = "error";
                try {
                    answer = normalizeAnswer(chatClient.prompt().system(systemPrompt)
                            .user(buildUserPrompt(context.documents(), request.question().trim())).call().content());
                    generated = NO_RESULT_RESPONSE.equals(answer) ? "reject" : "success";
                } finally {
                    metrics.recordStageDuration("generate", generated, System.nanoTime() - generationStart);
                }
                if (!NO_RESULT_RESPONSE.equals(answer)) answer += RagSources.footer(context.documents());
            }
            result = NO_RESULT_RESPONSE.equals(answer) ? "reject" : "success";
            return new QueryResponse(answer, context.ids().getFirst(), context.names());
        } catch (BusinessException error) {
            result = failureResult(error);
            if ("reject".equals(result)) metrics.recordRefusal("invalid_request");
            throw error;
        } catch (RuntimeException error) {
            throw queryFailed(error);
        } finally {
            metrics.recordRequest("sync", result);
            metrics.recordStageDuration("total", result, System.nanoTime() - start);
        }
    }

    /** 惰性执行范围检索，再透传真实模型增量；取消订阅会传递到上游HTTP流。 */
    public Flux<String> answerQuestionStream(QueryRequest request, List<Message> history) {
        return Flux.defer(() -> {
            long start = System.nanoTime();
            var result = new AtomicReference<>("cancel");
            return Flux.defer(() -> {
                List<Message> safeHistory = safeHistory(history);
                var context = prepare(request, safeHistory);
                if (context.documents().isEmpty()) return Flux.just(NO_RESULT_RESPONSE);
                long generationStart = System.nanoTime();
                var raw = chatClient.prompt().system(systemPrompt).messages(safeHistory)
                        .user(buildUserPrompt(context.documents(), request.question().trim())).stream().content();
                return normalizeStream(raw, RagSources.footer(context.documents()))
                        .doOnNext(chunk -> { if (NO_RESULT_RESPONSE.equals(chunk)) result.set("reject"); })
                        .doOnComplete(() -> result.compareAndSet("cancel", "success"))
                        .doOnError(error -> result.set("error"))
                        .doFinally(signal -> metrics.recordStageDuration("generate", result.get(), System.nanoTime() - generationStart));
            }).doOnNext(chunk -> { if (NO_RESULT_RESPONSE.equals(chunk)) result.set("reject"); })
                    .doOnComplete(() -> result.compareAndSet("cancel", "success"))
                    .doOnError(error -> {
                        result.set(failureResult(error));
                        if ("reject".equals(result.get())) metrics.recordRefusal("invalid_request");
                    })
                    .doFinally(signal -> {
                        metrics.recordRequest("stream", result.get());
                        metrics.recordStageDuration("total", result.get(), System.nanoTime() - start);
                    });
        }).subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(error -> error instanceof BusinessException ? error : queryFailed(error));
    }

    /** 前120字符探测拒答，随后逐块透传；短答案在结束时释放，不收集整段正常回答。 */
    private Flux<String> normalizeStream(Flux<String> source, String footer) {
        return Flux.defer(() -> {
            StringBuilder probe = new StringBuilder();
            boolean[] released = {false};
            boolean[] refused = {false};
            Flux<String> body = source.<String>handle((chunk, sink) -> {
                if (released[0]) { sink.next(chunk); return; }
                probe.append(chunk);
                if (isNoResultLike(probe.toString())) {
                    refused[0] = true;
                    sink.next(NO_RESULT_RESPONSE);
                    sink.complete();
                } else if (probe.length() >= 120) {
                    released[0] = true;
                    sink.next(probe.toString());
                    probe.setLength(0);
                }
            });
            return body.concatWith(Flux.defer(() -> {
                if (refused[0]) return Flux.empty();
                if (!released[0]) {
                    String answer = normalizeAnswer(probe.toString());
                    return Flux.just(NO_RESULT_RESPONSE.equals(answer) ? answer : answer + footer);
                }
                return Flux.just(footer);
            }));
        });
    }

    /** 复用同步/流式请求的校验、范围检索、名称和短事务计数。 */
    private QueryContext prepare(QueryRequest request, List<Message> history) {
        if (request == null || request.question() == null || request.question().isBlank()
                || request.question().length() > 20000
                || request.knowledgeBaseIds() == null || request.knowledgeBaseIds().isEmpty()
                || request.knowledgeBaseIds().stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择知识库并填写不超过20000字符的问题");
        }
        var vectorService = vectorProvider.getIfAvailable();
        if (vectorService == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "知识库问答需要先启用Embedding配置");
        }
        var ids = request.knowledgeBaseIds().stream().distinct().toList();
        String question = request.question().trim();
        try {
            // 校验先于模型请求；所有候选共用同一向量空间，不能在两路之间切换模型。
            var documents = modelAccess.read(() -> {
                checkInterrupted();
                vectorService.validateScope(ids);
                String rewritten = rewriteQuestion(question, history);
                checkInterrupted();
                return retrieve(vectorService, ids, question, rewritten);
            });
            if (documents.isEmpty()) metrics.recordRefusal("no_hit");
            String names = String.join("、", listService.getKnowledgeBaseNames(ids));
            persistence.incrementQuestionCounts(ids);
            return new QueryContext(ids, names, documents);
        } catch (BusinessException error) {
            throw error;
        } catch (RuntimeException error) {
            throw queryFailed(error);
        }
    }

    /** 历史开关与窗口对改写和回答同时生效，只接受用户/助手角色。 */
    private List<Message> safeHistory(List<Message> history) {
        if (!properties.getHistory().isEnabled() || history == null) return List.of();
        var supported = history.stream().filter(Objects::nonNull)
                .filter(message -> message instanceof UserMessage || message instanceof AssistantMessage)
                .filter(message -> message.getText() != null && !message.getText().isBlank()).toList();
        return supported.stream().skip(Math.max(0, supported.size() - properties.getHistory().getMaxMessages()))
                .map(message -> message instanceof UserMessage
                        ? (Message) new UserMessage(sanitizer.sanitize(message.getText()))
                        : (Message) new AssistantMessage(sanitizer.sanitize(message.getText()))).toList();
    }

    /** 改写仅用于召回；空回复和异常回退原问题，最终回答仍使用用户原问句。 */
    private String rewriteQuestion(String question, List<Message> history) {
        long start = System.nanoTime();
        String result = "success";
        try {
            if (!properties.getRewrite().isEnabled()) {
                metrics.recordRewriteFallback("disabled");
                return question;
            }
            StringBuilder context = new StringBuilder();
            for (Message message : history) {
                String text = message.getText();
                if (message instanceof AssistantMessage && text.length() > 200) text = text.substring(0, 200) + "...";
                context.append(message instanceof UserMessage ? "用户: " : "助手: ").append(text).append('\n');
            }
            String rewritten = chatClient.prompt().system(PromptSecurityConstants.ANTI_INJECTION_INSTRUCTION)
                    .user(rewriteTemplate.render(Map.of(
                            "question", sanitizer.wrapWithDelimiters("rewrite-question", sanitizer.sanitize(question)),
                            "history", sanitizer.wrapWithDelimiters("rewrite-history", context.toString()))))
                    .call().content();
            if (rewritten == null || rewritten.isBlank()) {
                metrics.recordRewriteFallback("blank");
                return question;
            }
            String normalized = rewritten.trim();
            if (normalized.equals(question)) metrics.recordRewriteFallback("unchanged");
            return normalized;
        } catch (RuntimeException error) {
            result = "error";
            // 取消导致的中断必须停止本轮，不能把它当作普通改写失败再发Embedding请求。
            if (Thread.currentThread().isInterrupted()) throw queryFailed(error);
            metrics.recordRewriteFallback("error");
            log.warn("知识库问题改写失败，使用原问题: error={}", ErrorLogSanitizer.summarize(error));
            return question;
        } finally {
            metrics.recordStageDuration("rewrite", result, System.nanoTime() - start);
        }
    }

    /** 按原问题紧凑长度分档；默认先改写检索，未命中才回退原问题。 */
    private List<Document> retrieve(KnowledgeBaseVectorService vectors, List<Long> ids, String original, String rewritten) {
        var search = properties.getSearch();
        int length = original.replaceAll("\\s+", "").length();
        int topK = length <= search.getShortQueryLength() ? search.getTopkShort()
                : length <= 12 ? search.getTopkMedium() : search.getTopkLong();
        double minScore = length <= search.getShortQueryLength() ? search.getMinScoreShort() : search.getMinScoreDefault();
        var candidates = new LinkedHashSet<>(List.of(rewritten, original));
        boolean merge = search.isMergeOriginalQuery() && candidates.size() > 1;
        long start = System.nanoTime();
        String result = "error";
        try {
            var merged = new LinkedHashMap<String, Document>();
            int route = 0;
            for (String query : candidates) {
                var hits = vectors.similaritySearch(query, ids, topK, minScore).stream()
                        .filter(document -> document.getText() != null && !document.getText().isBlank()).toList();
                metrics.recordRetrievalHits(merge ? (route == 0 ? "rewritten" : "original") : "single", hits.size());
                route++;
                if (!merge && !hits.isEmpty()) {
                    result = "success";
                    return hits;
                }
                for (Document document : hits) merged.merge(document.getId(), document, (before, after) ->
                        after.getScore() != null && (before.getScore() == null || after.getScore() > before.getScore()) ? after : before);
            }
            // 稳定排序使同分保持改写路优先，缺失分数排后；每个文档只保留最高分。
            var documents = merged.values().stream().sorted(Comparator.comparing(Document::getScore,
                    Comparator.nullsLast(Comparator.reverseOrder()))).limit(topK).toList();
            if (merge) metrics.recordRetrievalHits("merged", documents.size());
            result = documents.isEmpty() ? "reject" : "success";
            return documents;
        } finally {
            metrics.recordStageDuration("retrieve", result, System.nanoTime() - start);
        }
    }

    /** 业务输入拒绝与上游/数据库故障分别记录，避免把服务故障伪装成无命中。 */
    private String failureResult(Throwable error) {
        return error instanceof BusinessException business && business.getErrorCode() == ErrorCode.BAD_REQUEST ? "reject" : "error";
    }

    /** 阻塞准备阶段收到取消中断后，后续候选不再访问模型。 */
    private void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED, "查询已中断");
    }

    /** 将文档和问题作为带随机边界的数据填入user模板。 */
    private String buildUserPrompt(List<Document> documents, String question) {
        return userTemplate.render(Map.of(
                "context", sanitizer.wrapWithDelimiters("rag-context", sanitizer.sanitize(RagSources.context(documents))),
                "question", sanitizer.wrapWithDelimiters("rag-question", sanitizer.sanitize(question))));
    }

    /** 外部异常统一脱敏，不向SSE或持久化消息泄露供应商错误正文。 */
    private BusinessException queryFailed(Throwable error) {
        log.warn("知识库问答失败: error={}", ErrorLogSanitizer.summarize(error));
        return new BusinessException(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED, "知识库查询失败，请稍后重试");
    }

    private record QueryContext(List<Long> ids, String names, List<Document> documents) {}

    /** 沿用原项目的空回复/无信息回复收敛，拒答时不追加参考片段。 */
    private String normalizeAnswer(String answer) {
        if (answer == null || answer.isBlank()) return NO_RESULT_RESPONSE;
        String text = answer.trim();
        if (isNoResultLike(text)) return NO_RESULT_RESPONSE;
        return text;
    }

    /** 同步与流式探测共用原项目的无资料短语。 */
    private boolean isNoResultLike(String text) {
        return text.contains("没有找到相关信息") || text.contains("未检索到相关信息") || text.contains("信息不足")
                || text.contains("超出知识库范围") || text.contains("无法根据提供内容回答");
    }
}
