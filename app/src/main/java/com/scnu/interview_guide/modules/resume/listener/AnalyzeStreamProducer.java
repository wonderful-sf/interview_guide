package com.scnu.interview_guide.modules.resume.listener;

import com.scnu.interview_guide.common.async.AbstractStreamProducer;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 简历分析生产者：只定义消息内容与投递失败后的业务状态。 */
@Component
public class AnalyzeStreamProducer extends AbstractStreamProducer<AnalyzeStreamProducer.AnalyzeTaskPayload> {
    private final ResumePersistenceService persistenceService;

    public record AnalyzeTaskPayload(Long resumeId, int retryCount) {
    }

    public AnalyzeStreamProducer(RedisService redisService, ResumePersistenceService persistenceService) {
        super(redisService);
        this.persistenceService = persistenceService;
    }

    /** 发布首次分析任务。 */
    public boolean sendAnalyzeTask(Long resumeId) {
        return sendAnalyzeTask(resumeId, 0);
    }

    /** 发布带重试次数的分析任务。 */
    public boolean sendAnalyzeTask(Long resumeId, int retryCount) {
        return sendTask(new AnalyzeTaskPayload(resumeId, retryCount));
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
    protected Map<String, String> buildMessage(AnalyzeTaskPayload payload) {
        return Map.of(AsyncTaskStreamConstants.FIELD_RESUME_ID, payload.resumeId().toString(),
                AsyncTaskStreamConstants.FIELD_RETRY_COUNT, String.valueOf(payload.retryCount()));
    }

    @Override
    protected String payloadIdentifier(AnalyzeTaskPayload payload) {
        return "resumeId=" + payload.resumeId();
    }

    @Override
    protected void onSendFailed(AnalyzeTaskPayload payload) {
        persistenceService.markEnqueueFailed(payload.resumeId());
    }
}
