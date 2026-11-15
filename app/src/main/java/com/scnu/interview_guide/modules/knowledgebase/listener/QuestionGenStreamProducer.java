package com.scnu.interview_guide.modules.knowledgebase.listener;

import com.scnu.interview_guide.common.async.AbstractStreamProducer;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.knowledgebase.service.QuestionGenerationStateService;
import com.scnu.interview_guide.modules.knowledgebase.service.QuestionGenerationStateService.Task;
import org.springframework.stereotype.Component;

import java.util.Map;

/** 与原项目相同的 Redis Stream 生产者；消息只携带编号、代次和重试数。 */
@Component
public class QuestionGenStreamProducer extends AbstractStreamProducer<QuestionGenStreamProducer.Payload> {
    private final QuestionGenerationStateService tasks;
    public record Payload(Task task, int retryCount) { }

    public QuestionGenStreamProducer(RedisService redis, QuestionGenerationStateService tasks) {
        super(redis);
        this.tasks = tasks;
    }

    /** 投递一个已在数据库提交的题目生成任务。 */
    public boolean send(Task task, int retryCount) { return sendTask(new Payload(task, retryCount)); }

    @Override protected String taskDisplayName() { return "知识库题目生成"; }
    @Override protected String streamKey() { return AsyncTaskStreamConstants.KB_QUESTION_GEN_STREAM_KEY; }
    @Override protected String payloadIdentifier(Payload payload) { return "kbId=" + payload.task().kbId(); }
    @Override protected Map<String, String> buildMessage(Payload payload) {
        return Map.of(AsyncTaskStreamConstants.FIELD_KB_ID, payload.task().kbId().toString(),
                AsyncTaskStreamConstants.FIELD_ATTEMPT_ID, payload.task().attemptId(),
                AsyncTaskStreamConstants.FIELD_RETRY_COUNT, Integer.toString(payload.retryCount()));
    }
    @Override protected void onSendFailed(Payload payload) { tasks.enqueueFailed(payload.task()); }
}
