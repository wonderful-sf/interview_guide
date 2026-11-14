package com.scnu.interview_guide.modules.interview.listener;

import com.scnu.interview_guide.common.async.AbstractStreamProducer;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import org.springframework.stereotype.Component;
import java.util.Map;

@Component
public class EvaluateStreamProducer extends AbstractStreamProducer<EvaluateStreamProducer.Task> {
    private final InterviewPersistenceService persistence;
    public record Task(String sessionId, int retryCount) {}
    public EvaluateStreamProducer(RedisService redis, InterviewPersistenceService persistence) {
        super(redis); this.persistence = persistence;
    }
    /** 首次发送评估任务。 */
    public boolean sendEvaluateTask(String id) { return sendEvaluateTask(id, 0); }
    /** 携带正常重试次数发送任务。 */
    public boolean sendEvaluateTask(String id, int retry) { return sendTask(new Task(id, retry)); }
    @Override protected String taskDisplayName() { return "面试评估"; }
    @Override protected String streamKey() { return AsyncTaskStreamConstants.INTERVIEW_EVALUATE_STREAM_KEY; }
    @Override protected Map<String, String> buildMessage(Task task) {
        return Map.of(AsyncTaskStreamConstants.FIELD_SESSION_ID, task.sessionId(),
                AsyncTaskStreamConstants.FIELD_RETRY_COUNT, String.valueOf(task.retryCount()));
    }
    @Override protected String payloadIdentifier(Task task) { return "sessionId=" + task.sessionId(); }
    @Override protected void onSendFailed(Task task) { persistence.enqueueFailed(task.sessionId()); }
}
