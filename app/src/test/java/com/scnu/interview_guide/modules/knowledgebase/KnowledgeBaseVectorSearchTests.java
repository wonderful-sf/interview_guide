package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.mapper.*;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 验证输入边界、执行范围和失败语义；实际向量SQL另由隔离pgvector集成测试验证。 */
class KnowledgeBaseVectorSearchTests {
    @BeforeAll static void initializeLambdaMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "unit-test"),
                KnowledgeBaseEntity.class);
    }
    private final KnowledgeBaseMapper mapper = mock(KnowledgeBaseMapper.class);
    private final VectorStore store = mock(VectorStore.class);
    private final KnowledgeBaseVectorService service = new KnowledgeBaseVectorService(mapper,
            mock(KnowledgeBaseChunkService.class), store, mock(KnowledgeBaseVectorMapper.class),
            mock(KnowledgeBasePersistenceService.class), mock(KnowledgeBaseVectorTaskService.class));

    @Test void invalidInputsNeverReadDatabaseOrCallEmbedding() {
        bad(() -> service.similaritySearch(null, List.of(1L), 8, .28));
        bad(() -> service.similaritySearch(" \n", List.of(1L), 8, .28));
        bad(() -> service.similaritySearch("事务", null, 8, .28));
        bad(() -> service.similaritySearch("事务", List.of(), 8, .28));
        bad(() -> service.similaritySearch("事务", Arrays.asList(1L, null), 8, .28));
        bad(() -> service.similaritySearch("事务", List.of(0L), 8, .28));
        bad(() -> service.similaritySearch("事务", List.of(-1L), 8, .28));
        bad(() -> service.similaritySearch("事务", List.of(1L), 0, .28));
        for (double threshold : new double[]{-.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY}) {
            bad(() -> service.similaritySearch("事务", List.of(1L), 8, threshold));
        }
        verifyNoInteractions(mapper, store);
    }

    @Test void rejectsMissingOrUnfinishedSelectionBeforeEmbedding() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L)));
        bad(() -> service.similaritySearch("事务", List.of(1L, 2L), 8, .28));
        verifyNoInteractions(store);
    }

    @Test void trimsQueryDeduplicatesIdsAndPassesNativeFilterBeforeTopK() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L), entity(2L)));
        var hit = new Document("Java事务保证一致性", Map.of("kb_id", "2", "source_name", "Java笔记"));
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(hit));
        assertThat(service.similaritySearch("  事务 \n", List.of(1L, 2L, 1L), 3, .28)).containsExactly(hit);
        var request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(store).similaritySearch(request.capture());
        assertThat(request.getValue().getQuery()).isEqualTo("事务");
        assertThat(request.getValue().getTopK()).isEqualTo(3);
        assertThat(request.getValue().getSimilarityThreshold()).isEqualTo(.28);
        assertThat(request.getValue().getFilterExpression().type().name()).isEqualTo("IN");
    }

    @Test void documentsDeletedOrRequeuedDuringEmbeddingAreOmitted() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L), entity(2L)), List.of(entity(2L)));
        var old = new Document("旧正文", Map.of("kb_id", "1"));
        var ready = new Document("当前正文", Map.of("kb_id", "2"));
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(old, ready));
        assertThat(service.similaritySearch("事务", List.of(1L, 2L), 8, .28)).containsExactly(ready);
    }

    @Test void finalGuardDropsTemporaryOrOutOfScopeHitsAndLimitsResults() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L)));
        var pending = new Document("临时", Map.of("kb_id", "1", "kb_vector_job_id", "test-job"));
        var other = new Document("范围外", Map.of("kb_id", "9"));
        var ready = new Document("正文", Map.of("kb_id", "1"));
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(pending, other, ready, ready));
        assertThat(service.similaritySearch("事务", List.of(1L), 1, 0)).containsExactly(ready);
    }

    @Test void noHitsAreEmptyButUpstreamFailuresAre6004WithoutUnfilteredRetry() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L)));
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of()).thenReturn(null)
                .thenThrow(new IllegalStateException("test secret and question must not escape"));
        assertThat(service.similaritySearch("事务", List.of(1L), 8, .28)).isEmpty();
        assertThat(service.similaritySearch("事务", List.of(1L), 8, 1)).isEmpty();
        assertThatThrownBy(() -> service.similaritySearch("事务", List.of(1L), 8, .28))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED);
                    assertThat(error.getErrorCode().getCode()).isEqualTo(6004);
                    assertThat(error.getMessage()).doesNotContain("secret", "question");
                });
        verify(store, times(3)).similaritySearch(any(SearchRequest.class));
    }

    private void bad(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
    }

    private KnowledgeBaseEntity entity(long id) {
        var entity = new KnowledgeBaseEntity(); entity.setId(id); return entity;
    }
}
