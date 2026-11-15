package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.knowledgebase.listener.VectorizeStreamProducer;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** 上传和手动重做共用的排队入口，关闭 Embedding 时仍允许保存文档。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseVectorEnqueueService {
    private final KnowledgeBaseVectorTaskService tasks;
    private final VectorizeStreamProducer producer;
    private final KnowledgeBaseVectorizationProperties properties;
    private final ObjectProvider<KnowledgeBaseVectorService> vectors;
    private com.scnu.interview_guide.common.ai.EmbeddingAccess modelAccess=new com.scnu.interview_guide.common.ai.EmbeddingAccess();
    @org.springframework.beans.factory.annotation.Autowired
    void setModelAccess(com.scnu.interview_guide.common.ai.EmbeddingAccess access) { modelAccess=access; }

    /** 上传保存提交后尝试排队；关闭功能时如实返回 false。 */
    public boolean enqueueUpload(Long id) {
        if (!enabled()) return false;
        var task = modelAccess.read(() -> tasks.prepare(id));
        return task != null && producer.send(task, 0);
    }

    /** 手动重做：活动任务保持不变，投递失败向前端返回可重试错误。 */
    public void revectorize(Long id) {
        if (!enabled()) throw new BusinessException(ErrorCode.BAD_REQUEST, "请先开启 Embedding 和后台向量化配置");
        var task = modelAccess.read(() -> tasks.prepare(id));
        if (task != null && !producer.send(task, 0)) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_VECTORIZATION_FAILED, "任务投递失败，请重试");
        }
    }

    /** 同时检查后台任务开关和模型能力，避免关闭模型后误报排队。 */
    private boolean enabled() { return properties.isEnabled() && vectors.getIfAvailable() != null; }
}
