package com.scnu.interview_guide.modules.resume.listener;

import com.scnu.interview_guide.common.async.AbstractStreamConsumer;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumeAnalysisProperties;
import com.scnu.interview_guide.modules.resume.service.ResumeGradingService;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** 简历消费者：公共流程在父类，这里只定义领取、分析和保存等业务步骤。 */
@Component
public class AnalyzeStreamConsumer extends AbstractStreamConsumer<AnalyzeStreamConsumer.AnalyzePayload> {
    private final ResumeGradingService gradingService;
    private final ResumePersistenceService persistenceService;
    private final AnalyzeStreamProducer producer;
    private final ResumeAnalysisProperties properties;

    /** 一次分析的上下文：简历编号、执行凭证，以及尚未落库的模型结果。 */
    static final class AnalyzePayload {
        private final Long resumeId;
        private final String attemptId = UUID.randomUUID().toString();
        private ResumeAnalysisResponse analysis;

        AnalyzePayload(Long resumeId) {
            this.resumeId = resumeId;
        }
    }

    public AnalyzeStreamConsumer(RedisService redisService, ResumeGradingService gradingService,
                                 ResumePersistenceService persistenceService, AnalyzeStreamProducer producer,
                                 ResumeAnalysisProperties properties) {
        super(redisService);
        this.gradingService = gradingService;
        this.persistenceService = persistenceService;
        this.producer = producer;
        this.properties = properties;
    }

    @Override
    protected boolean isEnabled() {
        return properties.isEnabled();
    }

    @Override
    protected String taskDisplayName() {
        return "简历分析";
    }

    @Override
    protected String streamKey() {
        return AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY;
    }

    @Override
    protected String groupName() {
        return AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME;
    }

    @Override
    protected String consumerPrefix() {
        return AsyncTaskStreamConstants.RESUME_ANALYZE_CONSUMER_PREFIX;
    }

    @Override
    protected String threadName() {
        return "analyze-consumer";
    }

    @Override
    protected Duration pendingTimeout() {
        return properties.getProcessingTimeout();
    }

    @Override
    protected AnalyzePayload parsePayload(Map<String, String> data) {
        Long resumeId = Long.parseLong(data.get(AsyncTaskStreamConstants.FIELD_RESUME_ID));
        if (resumeId <= 0) throw new IllegalArgumentException("无效的简历编号");
        return new AnalyzePayload(resumeId);
    }

    @Override
    protected String payloadIdentifier(AnalyzePayload payload) {
        return "resumeId=" + payload.resumeId;
    }

    @Override
    protected boolean shouldSkip(AnalyzePayload payload) {
        return persistenceService.findById(payload.resumeId)
                .map(resume -> resume.getAnalyzeStatusEnum() == AsyncTaskStatus.COMPLETED)
                .orElse(true);
    }

    /** 只有从 PENDING 成功改为 PROCESSING 的执行者才调用模型。 */
    @Override
    protected boolean tryMarkProcessing(AnalyzePayload payload) {
        return persistenceService.claimAnalysis(payload.resumeId, payload.attemptId);
    }

    /** 读取正文并调用模型；耗时操作位于数据库事务之外。 */
    @Override
    protected void processBusiness(AnalyzePayload payload) {
        ResumeEntity resume = persistenceService.findById(payload.resumeId).orElse(null);
        if (resume == null) return;
        payload.analysis = gradingService.analyzeResume(resume.getResumeText(), payload.attemptId);
    }

    /** 核对执行权后，在同一个事务内保存报告并完成任务。 */
    @Override
    protected void markCompleted(AnalyzePayload payload) {
        if (payload.analysis != null) {
            persistenceService.completeAnalysis(payload.resumeId, payload.attemptId, payload.analysis);
        }
    }

    @Override
    protected void markFailed(AnalyzePayload payload) {
        persistenceService.failAnalysis(payload.resumeId, payload.attemptId, false);
    }

    @Override
    protected void retryMessage(AnalyzePayload payload, int retryCount) {
        if (persistenceService.failAnalysis(payload.resumeId, payload.attemptId, true)) {
            producer.sendAnalyzeTask(payload.resumeId, retryCount);
        }
    }

    @Override
    protected boolean renewTask(AnalyzePayload payload) {
        return persistenceService.renewAnalysis(payload.resumeId, payload.attemptId);
    }
}
