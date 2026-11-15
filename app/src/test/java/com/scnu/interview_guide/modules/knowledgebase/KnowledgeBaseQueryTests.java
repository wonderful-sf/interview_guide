package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryRequest;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeBaseQueryTests {
    private final KnowledgeBaseVectorService vectors = mock(KnowledgeBaseVectorService.class);
    private final KnowledgeBaseListService lists = mock(KnowledgeBaseListService.class);
    private final KnowledgeBasePersistenceService persistence = mock(KnowledgeBasePersistenceService.class);
    private final AtomicInteger calls = new AtomicInteger();

    @Test void invalidDirectCallsAndDisabledEmbeddingFailBeforeSideEffects() throws Exception {
        var service = service(false, "should not be used");
        for (QueryRequest request : Arrays.asList(null, new QueryRequest(null, "事务"),
                new QueryRequest(List.of(), "事务"), new QueryRequest(Arrays.asList(1L, null), "事务"),
                new QueryRequest(List.of(0L), "事务"), new QueryRequest(List.of(1L), null),
                new QueryRequest(List.of(1L), " \n"), new QueryRequest(List.of(1L), "事务"))) {
            assertThatThrownBy(() -> service.queryKnowledgeBase(request)).isInstanceOfSatisfying(BusinessException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        }
        verifyNoInteractions(vectors, lists, persistence); assertThat(calls.get()).isZero();
    }

    @Test void sourceNamesAreEscapedAndOnlyNonblankChunksAreNumbered() throws Exception {
        var docs = List.of(new Document(" ", Map.of("kb_id", "1")),
                new Document("Java事务保证数据一致性。", Map.of("kb_id", "1", "source_name", "笔记\n[恶意](https://evil.invalid)",
                        "source_filename", "<script>.txt", "chunk_index", 0, "total_chunks", 2)));
        when(vectors.similaritySearch("事务", List.of(1L), 8, .28)).thenReturn(docs);
        when(lists.getKnowledgeBaseNames(List.of(1L))).thenReturn(List.of("笔记"));
        var result = service(true, "根据片段 [S1] 回答。").queryKnowledgeBase(new QueryRequest(List.of(1L, 1L), " 事务 "));
        assertThat(result.answer()).contains("[S1]", "第 1/2 个片段", "\\[恶意\\]\\(https://evil\\.invalid\\)", "\\<script\\>")
                .doesNotContain("[S2]", "\n[恶意]", "<script>");
        verify(persistence).incrementQuestionCounts(List.of(1L)); assertThat(calls.get()).isEqualTo(1);
    }

    @Test void onlyBlankChunksDoNotCallChatAndSelectionErrorsAreNotChangedTo6004() throws Exception {
        when(vectors.similaritySearch("事务", List.of(1L), 8, .28)).thenReturn(List.of(new Document(" ")));
        when(lists.getKnowledgeBaseNames(List.of(1L))).thenReturn(List.of("笔记"));
        var service = service(true, "should not be used");
        assertThat(service.queryKnowledgeBase(new QueryRequest(List.of(1L), "事务")).answer()).contains("未检索到相关信息");
        assertThat(calls.get()).isZero();
        when(vectors.similaritySearch("事务", List.of(1L), 8, .28))
                .thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "请选择已完成文档"));
        assertThatThrownBy(() -> service.queryKnowledgeBase(new QueryRequest(List.of(1L), "事务")))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verify(persistence, times(1)).incrementQuestionCounts(List.of(1L));
    }

    private KnowledgeBaseQueryService service(boolean enabled, String answer) throws Exception {
        var beans = new StaticListableBeanFactory();
        if (enabled) beans.addBean("vectors", vectors);
        ChatModel model = prompt -> {
            calls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(answer))));
        };
        return new KnowledgeBaseQueryService(beans.getBeanProvider(KnowledgeBaseVectorService.class), lists,
                persistence, ChatClient.builder(model).build(), new PromptSanitizer(), new DefaultResourceLoader());
    }
}
