package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.listener.VectorizeStreamProducer;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorTaskService.Task;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 上传和手动重做共用的排队入口，关闭 Embedding 时仍允许保存文档。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseVectorEnqueueService {
    private final KnowledgeBaseVectorTaskService tasks;
    private final VectorizeStreamProducer producer;
    private final KnowledgeBaseVectorizationProperties properties;
    private final PythonAiClient pythonAi;
    private final EmbeddingAccess modelAccess;

    /** 上传保存提交后尝试排队；关闭功能时如实返回 false。 */
    public boolean enqueueUpload(Long id) {
        var task = modelAccess.read(() -> enabled() ? tasks.prepare(id) : null);
        return task != null && producer.send(task, 0);
    }

    /** 手动重做：活动任务保持不变，投递失败向前端返回可重试错误。 */
    public void revectorize(Long id) {
        var task = modelAccess.read(() -> {
            if (!enabled()) throw new BusinessException(ErrorCode.BAD_REQUEST, "请先配置向量模型并启用后台向量化");
            return tasks.prepare(id);
        });
        if (task != null && !producer.send(task, 0)) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_VECTORIZATION_FAILED, "任务投递失败，请重试");
        }
    }

    /** 切换事务提交后再投递，投递失败沿用原有文档状态和重试入口。 */
    public void publishRebuild(List<Task> rebuilt) {
        for (var task : rebuilt) producer.send(task, 0);
    }

    /** 同时检查后台任务开关和模型能力，避免关闭模型后误报排队。 */
    private boolean enabled() { return properties.isEnabled() && pythonAi.embeddingConfigured(); }
}
