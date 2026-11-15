package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.ai.PromptSecurityConstants;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryRequest;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryResponse;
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
import java.util.Map;
import java.util.List;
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

    public KnowledgeBaseQueryService(ObjectProvider<KnowledgeBaseVectorService> vectorProvider,
            KnowledgeBaseListService listService, KnowledgeBasePersistenceService persistence,
            ChatClient chatClient, PromptSanitizer sanitizer, ResourceLoader resources) throws IOException {
        this.vectorProvider = vectorProvider;
        this.listService = listService;
        this.persistence = persistence;
        this.chatClient = chatClient;
        this.sanitizer = sanitizer;
        this.systemPrompt = resources.getResource("classpath:prompts/knowledgebase-query-system.st")
                .getContentAsString(StandardCharsets.UTF_8) + PromptSecurityConstants.ANTI_INJECTION_INSTRUCTION;
        this.userTemplate = new PromptTemplate(resources.getResource("classpath:prompts/knowledgebase-query-user.st")
                .getContentAsString(StandardCharsets.UTF_8));
    }

    /** 对选中的已完成文档提问，返回完整 Markdown 答案；无命中不调用聊天模型。 */
    public QueryResponse queryKnowledgeBase(QueryRequest request) {
        var context = prepare(request);
        try {
            String answer = NO_RESULT_RESPONSE;
            if (!context.documents().isEmpty()) {
                answer = normalizeAnswer(chatClient.prompt().system(systemPrompt)
                        .user(buildUserPrompt(context.documents(), request.question().trim())).call().content());
                if (!NO_RESULT_RESPONSE.equals(answer)) answer += RagSources.footer(context.documents());
            }
            return new QueryResponse(answer, context.ids().getFirst(), context.names());
        } catch (BusinessException error) {
            throw error;
        } catch (RuntimeException error) {
            throw queryFailed(error);
        }
    }

    /** 惰性执行范围检索，再透传真实模型增量；取消订阅会传递到上游HTTP流。 */
    public Flux<String> answerQuestionStream(QueryRequest request, List<Message> history) {
        return Flux.defer(() -> {
            var context = prepare(request);
            if (context.documents().isEmpty()) return Flux.just(NO_RESULT_RESPONSE);
            // 历史只保留最近10条，角色与内容仍按用户数据处理，不允许system角色混入。
            List<Message> supported = history == null ? List.of() : history.stream()
                    .filter(message -> message instanceof UserMessage || message instanceof AssistantMessage).toList();
            List<Message> safeHistory = supported.stream().skip(Math.max(0, supported.size() - 10L))
                    .map(message -> message instanceof UserMessage
                            ? (Message) new UserMessage(sanitizer.sanitize(message.getText()))
                            : (Message) new AssistantMessage(sanitizer.sanitize(message.getText())))
                    .toList();
            var raw = chatClient.prompt().system(systemPrompt).messages(safeHistory)
                    .user(buildUserPrompt(context.documents(), request.question().trim())).stream().content();
            return normalizeStream(raw, RagSources.footer(context.documents()));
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
    private QueryContext prepare(QueryRequest request) {
        if (request == null || request.question() == null || request.question().isBlank()
                || request.knowledgeBaseIds() == null || request.knowledgeBaseIds().isEmpty()
                || request.knowledgeBaseIds().stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择知识库并填写问题");
        }
        var vectorService = vectorProvider.getIfAvailable();
        if (vectorService == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "知识库问答需要先启用Embedding配置");
        }
        var ids = request.knowledgeBaseIds().stream().distinct().toList();
        String question = request.question().trim();
        try {
            // 先复用上一小步的范围/完成状态校验；本步固定最多8块、最低分数0.28。
            var documents = vectorService.similaritySearch(question, ids, 8, .28).stream()
                    .filter(doc -> doc.getText() != null && !doc.getText().isBlank()).toList();
            String names = String.join("、", listService.getKnowledgeBaseNames(ids));
            persistence.incrementQuestionCounts(ids);
            return new QueryContext(ids, names, documents);
        } catch (BusinessException error) {
            throw error;
        } catch (RuntimeException error) {
            throw queryFailed(error);
        }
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
