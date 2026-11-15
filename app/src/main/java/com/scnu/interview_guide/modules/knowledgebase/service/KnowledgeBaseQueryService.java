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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 同步 RAG：范围检索、片段提示词、生成答案与真实来源尾注；模型调用不占数据库事务。 */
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
            String answer = NO_RESULT_RESPONSE;
            if (!documents.isEmpty()) {
                String userPrompt = userTemplate.render(Map.of(
                        "context", sanitizer.wrapWithDelimiters("rag-context", sanitizer.sanitize(RagSources.context(documents))),
                        "question", sanitizer.wrapWithDelimiters("rag-question", sanitizer.sanitize(question))));
                answer = normalizeAnswer(chatClient.prompt().system(systemPrompt).user(userPrompt).call().content());
                if (!NO_RESULT_RESPONSE.equals(answer)) answer += RagSources.footer(documents);
            }
            return new QueryResponse(answer, ids.getFirst(), names);
        } catch (BusinessException error) {
            throw error;
        } catch (RuntimeException error) {
            log.warn("知识库问答失败: kbCount={}, error={}", ids.size(), ErrorLogSanitizer.summarize(error));
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED, "知识库查询失败，请稍后重试");
        }
    }

    /** 沿用原项目的空回复/无信息回复收敛，拒答时不追加参考片段。 */
    private String normalizeAnswer(String answer) {
        if (answer == null || answer.isBlank()) return NO_RESULT_RESPONSE;
        String text = answer.trim();
        if (text.contains("没有找到相关信息") || text.contains("未检索到相关信息") || text.contains("信息不足")
                || text.contains("超出知识库范围") || text.contains("无法根据提供内容回答")) return NO_RESULT_RESPONSE;
        return text;
    }
}
