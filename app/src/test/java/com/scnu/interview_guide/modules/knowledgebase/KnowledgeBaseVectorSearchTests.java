package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.VectorChunk;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.mapper.*;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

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
    private final PythonAiClient client = mock(PythonAiClient.class);
    private final KnowledgeBaseVectorService service = new KnowledgeBaseVectorService(mapper,
            mock(KnowledgeBaseChunkService.class), client, mock(LlmProviderConfigService.class), mock(KnowledgeBaseVectorMapper.class),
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
        verifyNoInteractions(mapper, client);
    }

    @Test void rejectsMissingOrUnfinishedSelectionBeforeEmbedding() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L)));
        bad(() -> service.similaritySearch("事务", List.of(1L, 2L), 8, .28));
        verifyNoInteractions(client);
    }

    @Test void trimsQueryDeduplicatesIdsAndPassesNativeFilterBeforeTopK() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L), entity(2L)));
        var hit = chunk("Java事务保证一致性", Map.of("kb_id", "2", "source_name", "Java笔记"));
        when(client.searchKnowledgeVectors("事务", List.of("1", "2"), 3, .28, null)).thenReturn(List.of(hit));
        assertThat(service.similaritySearch("  事务 \n", List.of(1L, 2L, 1L), 3, .28)).containsExactly(hit);
        verify(client).searchKnowledgeVectors("事务", List.of("1", "2"), 3, .28, null);
    }

    @Test void documentsDeletedOrRequeuedDuringEmbeddingAreOmitted() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L), entity(2L)), List.of(entity(2L)));
        var old = chunk("旧正文", Map.of("kb_id", "1"));
        var ready = chunk("当前正文", Map.of("kb_id", "2"));
        when(client.searchKnowledgeVectors(anyString(), anyList(), anyInt(), anyDouble(), isNull())).thenReturn(List.of(old, ready));
        assertThat(service.similaritySearch("事务", List.of(1L, 2L), 8, .28)).containsExactly(ready);
    }

    @Test void finalGuardDropsTemporaryOrOutOfScopeHitsAndLimitsResults() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L)));
        var pending = chunk("临时", Map.of("kb_id", "1", "kb_vector_job_id", "test-job"));
        var other = chunk("范围外", Map.of("kb_id", "9"));
        var ready = chunk("正文", Map.of("kb_id", "1"));
        when(client.searchKnowledgeVectors(anyString(), anyList(), anyInt(), anyDouble(), isNull())).thenReturn(List.of(pending, other, ready, ready));
        assertThat(service.similaritySearch("事务", List.of(1L), 1, 0)).containsExactly(ready);
    }

    @Test void noHitsAreEmptyButUpstreamFailuresAre6004WithoutUnfilteredRetry() {
        when(mapper.selectList(any())).thenReturn(List.of(entity(1L)));
        when(client.searchKnowledgeVectors(anyString(), anyList(), anyInt(), anyDouble(), isNull())).thenReturn(List.of()).thenReturn(null)
                .thenThrow(new IllegalStateException("test secret and question must not escape"));
        assertThat(service.similaritySearch("事务", List.of(1L), 8, .28)).isEmpty();
        assertThat(service.similaritySearch("事务", List.of(1L), 8, 1)).isEmpty();
        assertThatThrownBy(() -> service.similaritySearch("事务", List.of(1L), 8, .28))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED);
                    assertThat(error.getErrorCode().getCode()).isEqualTo(6004);
                    assertThat(error.getMessage()).doesNotContain("secret", "question");
                });
        verify(client, times(3)).searchKnowledgeVectors(anyString(), anyList(), anyInt(), anyDouble(), isNull());
    }

    private VectorChunk chunk(String content, Map<String, Object> metadata) {
        return new VectorChunk(content, content, metadata, .9);
    }

    private void bad(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
    }

    private KnowledgeBaseEntity entity(long id) {
        var entity = new KnowledgeBaseEntity(); entity.setId(id); return entity;
    }
}
