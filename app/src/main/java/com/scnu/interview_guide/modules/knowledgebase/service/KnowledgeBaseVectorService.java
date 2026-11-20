package com.scnu.interview_guide.modules.knowledgebase.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseMapper;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseVectorMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 向量入库与相似度检索；模型调用不占用数据库事务。 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnExpression("${app.ai.providers-enabled:false} || ${app.embedding.enabled:false}")
public class KnowledgeBaseVectorService {
    private static final int BATCH_SIZE = 10;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseChunkService chunkService;
    private final VectorStore vectorStore;
    private final KnowledgeBaseVectorMapper vectorMapper;
    private final KnowledgeBasePersistenceService persistence;
    private final KnowledgeBaseVectorTaskService tasks;
    private com.scnu.interview_guide.common.ai.EmbeddingAccess modelAccess=new com.scnu.interview_guide.common.ai.EmbeddingAccess();
    @org.springframework.beans.factory.annotation.Autowired
    void setModelAccess(com.scnu.interview_guide.common.ai.EmbeddingAccess access) { modelAccess=access; }

    /**
     * 将问题向量化并检索选中知识库的正式分块，返回正文、来源 metadata 和相似度分数。
     * 空范围或未完成文档会被拒绝，不允许无过滤检索临时数据；未命中返回空列表。
     */
    public List<Document> similaritySearch(String query, List<Long> knowledgeBaseIds, int topK, double minScore) {
        return modelAccess.read(() -> searchInternal(query,knowledgeBaseIds,topK,minScore));
    }

    /** 同一次检索持有模型读锁，避免查询向量生成后默认模型和正式向量被切换。 */
    private List<Document> searchInternal(String query,List<Long> knowledgeBaseIds,int topK,double minScore) {
        if (query == null || query.isBlank() || knowledgeBaseIds == null || knowledgeBaseIds.isEmpty()
                || knowledgeBaseIds.stream().anyMatch(id -> id == null || id <= 0)
                || topK < 1 || !Double.isFinite(minScore) || minScore < 0 || minScore > 1) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "问题、知识库范围或检索参数无效");
        }
        List<Long> ids = knowledgeBaseIds.stream().distinct().toList();
        try {
            if (completedIds(ids).size() != ids.size()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择存在且已完成向量化的知识库");
            }
            // ID 已校验为正 Long，并且入库的 kb_id 类型为字符串；过滤在数据库 LIMIT 之前执行。
            String values = ids.stream().map(id -> "'" + id + "'").collect(Collectors.joining(","));
            var request = SearchRequest.builder().query(query.trim()).topK(topK)
                    .similarityThreshold(minScore).filterExpression("kb_id in [" + values + "]").build();
            List<Document> hits = vectorStore.similaritySearch(request);
            if (hits == null || hits.isEmpty()) return List.of();

            // 模型等待期间可能删除或重新向量化，返回前重新检查，避免交出已失效文档的旧分块。
            Set<String> ready = completedIds(ids);
            return hits.stream()
                    .filter(doc -> ready.contains(doc.getMetadata().get("kb_id")))
                    .filter(doc -> !doc.getMetadata().containsKey("kb_vector_job_id"))
                    .limit(topK).toList();
        } catch (BusinessException error) {
            throw error;
        } catch (RuntimeException error) {
            log.warn("知识库向量检索失败: kbCount={}, error={}", ids.size(), ErrorLogSanitizer.summarize(error));
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_QUERY_FAILED, "向量检索失败，请稍后重试");
        }
    }

    /** 只读取选中文档的完成状态与编号，不加载大段正文，也不更新访问或提问次数。 */
    public void validateScope(List<Long> ids) {
        if (completedIds(ids).size() != ids.size()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择存在且已完成向量化的知识库");
        }
    }

    /** 只查询完成编号，供改写前校验及检索后复核。 */
    private Set<String> completedIds(List<Long> ids) {
        return knowledgeBaseMapper.selectList(Wrappers.<KnowledgeBaseEntity>lambdaQuery()
                        .select(KnowledgeBaseEntity::getId)
                        .in(KnowledgeBaseEntity::getId, ids)
                        .eq(KnowledgeBaseEntity::getVectorStatus, "COMPLETED"))
                .stream().map(entity -> entity.getId().toString()).collect(Collectors.toSet());
    }

    /** 为已保存文档生成向量；全部批次成功才替换旧结果，返回实际分块数。 */
    public int vectorizeAndStore(Long id, String attemptId) {
        return modelAccess.read(() -> vectorizeInternal(id,attemptId));
    }

    /** 所有批次与最终激活使用同一默认向量空间。 */
    private int vectorizeInternal(Long id,String attemptId) {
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
