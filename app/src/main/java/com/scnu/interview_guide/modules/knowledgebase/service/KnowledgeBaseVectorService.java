package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseVectorMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.List;
import java.util.UUID;

/** 分块→分批 Embedding/入库→短事务替换正式向量，耗时调用不占用数据库事务。 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.embedding", name = "enabled", havingValue = "true")
public class KnowledgeBaseVectorService {
    private static final int BATCH_SIZE = 10;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseChunkService chunkService;
    private final VectorStore vectorStore;
    private final KnowledgeBaseVectorMapper vectorMapper;
    private final KnowledgeBasePersistenceService persistence;
    private final KnowledgeBaseVectorTaskService tasks;

    /** 为已保存文档生成向量；全部批次成功才替换旧结果，返回实际分块数。 */
    public int vectorizeAndStore(Long id, String attemptId) {
        Assert.isTrue(id != null && id > 0, "知识库 ID 必须有效");
        var entity = knowledgeBaseMapper.selectById(id);
        if (entity == null) throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);

        String jobId = UUID.randomUUID().toString();
        try {
            heartbeat(id, attemptId);
            List<Document> chunks = chunkService.split(entity);
            if (chunks.isEmpty()) {
                throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_VECTORIZATION_FAILED,
                        "正文过短，没有可向量化的分块");
            }
            for (Document chunk : chunks) {
                chunk.getMetadata().put("kb_id", "pending:" + id + ":" + jobId);
                chunk.getMetadata().put("kb_target_id", id.toString());
                chunk.getMetadata().put("kb_vector_job_id", jobId);
                chunk.getMetadata().put("kb_vector_attempt_id", attemptId);
            }
            for (int start = 0; start < chunks.size(); start += BATCH_SIZE) {
                heartbeat(id, attemptId);
                vectorStore.add(chunks.subList(start, Math.min(start + BATCH_SIZE, chunks.size())));
            }
            persistence.activateVectorJob(id, attemptId, jobId, chunks.size());
            return chunks.size();
        } catch (RuntimeException error) {
            try {
                vectorMapper.deleteJob(jobId);
            } catch (RuntimeException cleanupError) {
                log.warn("临时向量清理失败，待清理任务: jobId={}, error={}", jobId,
                        ErrorLogSanitizer.summarize(cleanupError));
            }
            log.warn("知识库向量化失败: kbId={}, jobId={}, error={}", id, jobId,
                    ErrorLogSanitizer.summarize(error));
            if (error instanceof BusinessException business) throw business;
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_VECTORIZATION_FAILED);
        }
    }

    /** 批次间检查并续期执行权；调用等待期间另由消费者定时心跳。 */
    private void heartbeat(Long id, String attemptId) {
        if (attemptId == null || !tasks.renew(new KnowledgeBaseVectorTaskService.Task(id, attemptId))) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_VECTORIZATION_FAILED, "向量任务执行权已失效");
        }
    }
}
