package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient.TextResult;
import com.scnu.interview_guide.infrastructure.ai.VectorChunk;
import com.scnu.interview_guide.modules.knowledgebase.dto.QueryRequest;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.modules.knowledgebase.metrics.RagMetrics;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeBaseQueryTests {
    private final KnowledgeBaseVectorService vectors = mock(KnowledgeBaseVectorService.class);
    private final KnowledgeBaseListService lists = mock(KnowledgeBaseListService.class);
    private final KnowledgeBasePersistenceService persistence = mock(KnowledgeBasePersistenceService.class);
    private final AtomicInteger calls = new AtomicInteger();

    @Test void realStreamPublishesBeforeCompletionAndCancellationReachesModel() throws Exception {
        ready();
        var cancelled = new AtomicBoolean();
        var client = mock(PythonAiClient.class);
        when(client.streamKnowledgeAnswer(anyMap(), isNull())).thenReturn(
                Flux.concat(Flux.just("根据事务资料回答。".repeat(20)), Flux.never()).doOnCancel(() -> cancelled.set(true)));
        var result = service(true, client).answerQuestionStream(new QueryRequest(List.of(1L), "事务"), List.of())
                .take(1).collectList().block(java.time.Duration.ofSeconds(5));
        assertThat(result).hasSize(1); assertThat(result.getFirst()).contains("事务").doesNotContain("参考片段");
        assertThat(cancelled.get()).isTrue();
    }

    @Test void splitRefusalCancelsRestAndEachSubscriptionHasOwnProbe() throws Exception {
        ready();
        var cancelled = new AtomicBoolean();
        var client = mock(PythonAiClient.class);
        when(client.streamKnowledgeAnswer(anyMap(), isNull())).thenReturn(
                Flux.concat(Flux.just("抱歉，信息", "不足，无法回答。"), Flux.never()).doOnCancel(() -> cancelled.set(true)));
        var stream = service(true, client).answerQuestionStream(new QueryRequest(List.of(1L), "事务"), List.of());
        for (int i = 0; i < 2; i++) {
            assertThat(stream.collectList().block(java.time.Duration.ofSeconds(5))).hasSize(1)
                    .first().asString().contains("未检索到相关信息").doesNotContain("参考片段");
        }
        assertThat(cancelled.get()).isTrue();
    }

    private void ready() {
        when(vectors.similaritySearch("事务", List.of(1L), 20, .25))
                .thenReturn(List.of(new VectorChunk("hit", "Java事务保证数据一致性。", Map.of(), null)));
        when(lists.getKnowledgeBaseNames(List.of(1L))).thenReturn(List.of("笔记"));
    }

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
        var docs = List.of(new VectorChunk("blank", " ", Map.of("kb_id", "1"), null),
                new VectorChunk("hit", "Java事务保证数据一致性。", Map.of("kb_id", "1", "source_name", "笔记\n[恶意](https://evil.invalid)",
                        "source_filename", "<script>.txt", "chunk_index", 0, "total_chunks", 2), .8));
        when(vectors.similaritySearch("事务", List.of(1L), 20, .25)).thenReturn(docs);
        when(lists.getKnowledgeBaseNames(List.of(1L))).thenReturn(List.of("笔记"));
        var result = service(true, "根据片段 [S1] 回答。").queryKnowledgeBase(new QueryRequest(List.of(1L, 1L), " 事务 "));
        assertThat(result.answer()).contains("[S1]", "第 1/2 个片段", "\\[恶意\\]\\(https://evil\\.invalid\\)", "\\<script\\>")
                .doesNotContain("[S2]", "\n[恶意]", "<script>");
        verify(persistence).incrementQuestionCounts(List.of(1L)); assertThat(calls.get()).isEqualTo(1);
    }

    @Test void onlyBlankChunksDoNotCallChatAndSelectionErrorsAreNotChangedTo6004() throws Exception {
        when(vectors.similaritySearch("事务", List.of(1L), 20, .25))
                .thenReturn(List.of(new VectorChunk("blank", " ", Map.of(), null)));
        when(lists.getKnowledgeBaseNames(List.of(1L))).thenReturn(List.of("笔记"));
        var service = service(true, "should not be used");
        assertThat(service.queryKnowledgeBase(new QueryRequest(List.of(1L), "事务")).answer()).contains("未检索到相关信息");
        assertThat(calls.get()).isZero();
        when(vectors.similaritySearch("事务", List.of(1L), 20, .25))
                .thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "请选择已完成文档"));
        assertThatThrownBy(() -> service.queryKnowledgeBase(new QueryRequest(List.of(1L), "事务")))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verify(persistence, times(1)).incrementQuestionCounts(List.of(1L));
    }

    private KnowledgeBaseQueryService service(boolean enabled, String answer) throws Exception {
        var client = mock(PythonAiClient.class);
        when(client.generate(eq("knowledge-answer"), anyMap(), isNull(), eq(TextResult.class))).thenAnswer(call -> {
            calls.incrementAndGet();
            return new TextResult(answer);
        });
        return service(enabled, client);
    }

    private KnowledgeBaseQueryService service(boolean enabled, PythonAiClient client) {
        var beans = new StaticListableBeanFactory();
        if (enabled) beans.addBean("vectors", vectors);
        var properties = new KnowledgeBaseQueryProperties();
        properties.getRewrite().setEnabled(false);
        return new KnowledgeBaseQueryService(beans.getBeanProvider(KnowledgeBaseVectorService.class), lists,
                persistence, client, mock(LlmProviderConfigService.class), new PromptSanitizer(),
                properties, new RagMetrics(beans.getBeanProvider(MeterRegistry.class), properties), new EmbeddingAccess());
    }
}
