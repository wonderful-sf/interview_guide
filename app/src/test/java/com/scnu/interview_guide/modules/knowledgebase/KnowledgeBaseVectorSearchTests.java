package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.VectorChunk;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.mapper.*;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 验证范围检查和检索调用；分块过滤由隔离 pgvector 集成测试验证。 */
class KnowledgeBaseVectorSearchTests {
    @BeforeAll static void initializeLambdaMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "unit-test"),
                KnowledgeBaseEntity.class);
    }
    private final KnowledgeBaseMapper mapper = mock(KnowledgeBaseMapper.class);
    private final PythonAiClient client = mock(PythonAiClient.class);
    private final KnowledgeBaseVectorService service = new KnowledgeBaseVectorService(mapper,
            mock(KnowledgeBaseChunkService.class), client, mock(KnowledgeBaseVectorMapper.class),
            mock(KnowledgeBasePersistenceService.class), mock(KnowledgeBaseVectorTaskService.class));

    @Test void emptyScopeNeverReadsDatabaseOrCallsEmbedding() {
        bad(() -> service.validateScope(List.of()));
        verifyNoInteractions(mapper, client);
    }

    @Test void rejectsMissingOrUnfinishedSelectionBeforeEmbedding() {
        when(mapper.selectCount(any())).thenReturn(1L);
        bad(() -> service.validateScope(List.of(1L, 2L)));
        verify(mapper).selectCount(any());
        verifyNoInteractions(client);
    }

    @Test void delegatesSearchToPythonWithoutRecheckingCompletion() {
        var hit = chunk("Java事务保证一致性", Map.of("kb_id", "2", "source_name", "Java笔记"));
        when(client.searchKnowledgeVectors("事务", List.of("1", "2"), 3, .28)).thenReturn(List.of(hit));
        assertThat(service.similaritySearch("  事务 \n", List.of(1L, 2L), 3, .28)).containsExactly(hit);
        verify(client).searchKnowledgeVectors("事务", List.of("1", "2"), 3, .28);
        verifyNoInteractions(mapper);
    }

    @Test void noHitsAreEmptyButUpstreamFailuresAre6004WithoutUnfilteredRetry() {
        when(client.searchKnowledgeVectors(anyString(), anyList(), anyInt(), anyDouble())).thenReturn(List.of())
                .thenThrow(new IllegalStateException("test secret and question must not escape"));
        assertThat(service.similaritySearch("事务", List.of(1L), 8, .28)).isEmpty();
        assertThatThrownBy(() -> service.similaritySearch("事务", List.of(1L), 8, .28))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED);
                    assertThat(error.getErrorCode().getCode()).isEqualTo(6004);
                    assertThat(error.getMessage()).doesNotContain("secret", "question");
                });
        verify(client, times(2)).searchKnowledgeVectors(anyString(), anyList(), anyInt(), anyDouble());
        verifyNoInteractions(mapper);
    }

    private VectorChunk chunk(String content, Map<String, Object> metadata) {
        return new VectorChunk(content, content, metadata, .9);
    }

    private void bad(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
    }

}
