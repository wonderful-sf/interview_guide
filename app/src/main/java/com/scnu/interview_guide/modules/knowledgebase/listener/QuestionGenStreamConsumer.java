package com.scnu.interview_guide.modules.knowledgebase.listener;

import com.scnu.interview_guide.common.async.AbstractStreamConsumer;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.scnu.interview_guide.modules.knowledgebase.service.QuestionGenerationStateService.Task;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** 复用公共消费模板：领取→检索与AI出题→原子替换，失败至多重试三次。 */
@Component
@ConditionalOnExpression("${app.ai.providers-enabled:false} || ${app.embedding.enabled:false}")
public class QuestionGenStreamConsumer extends AbstractStreamConsumer<Task> {
    private final QuestionGenerationStateService tasks;
    private final KnowledgeBaseQuestionGenerationService generator;
    private final QuestionGenStreamProducer producer;
    private final QuestionGenerationProperties properties;

    public QuestionGenStreamConsumer(RedisService redis, QuestionGenerationStateService tasks,
            KnowledgeBaseQuestionGenerationService generator, QuestionGenStreamProducer producer,
            QuestionGenerationProperties properties) {
        super(redis);
        this.tasks = tasks;
        this.generator = generator;
        this.producer = producer;
        this.properties = properties;
    }

    @Override protected boolean isEnabled() { return properties.isEnabled(); }
    @Override protected String taskDisplayName() { return "知识库题目生成"; }
    @Override protected String streamKey() { return AsyncTaskStreamConstants.KB_QUESTION_GEN_STREAM_KEY; }
    @Override protected String groupName() { return AsyncTaskStreamConstants.KB_QUESTION_GEN_GROUP_NAME; }
    @Override protected String consumerPrefix() { return AsyncTaskStreamConstants.KB_QUESTION_GEN_CONSUMER_PREFIX; }
    @Override protected String threadName() { return "question-gen-consumer"; }
    @Override protected Duration pendingTimeout() { return properties.getProcessingTimeout(); }
    @Override protected Task parsePayload(Map<String, String> data) {
        long id = Long.parseLong(data.get(AsyncTaskStreamConstants.FIELD_KB_ID));
        String attempt = data.get(AsyncTaskStreamConstants.FIELD_ATTEMPT_ID);
        if (id <= 0 || attempt == null || !UUID.fromString(attempt).toString().equals(attempt)) {
            throw new IllegalArgumentException("无效的题目生成任务");
        }
        return new Task(id, attempt);
    }
    @Override protected String payloadIdentifier(Task task) { return "kbId=" + task.kbId(); }
    @Override protected boolean shouldSkip(Task task) { return false; }
    @Override protected boolean tryMarkProcessing(Task task) { return tasks.claim(task); }
    @Override protected void processBusiness(Task task) { generator.executeGeneration(task); }
    // 题目替换与完成状态已由同一个数据库事务提交，不能在这里再次覆盖状态。
    @Override protected void markCompleted(Task task) { }
    @Override protected void markFailed(Task task) { tasks.fail(task, false); }
    @Override protected void retryMessage(Task task, int retryCount) {
        Task next = tasks.fail(task, true);
        if (next != null) producer.send(next, retryCount);
    }
    @Override protected boolean renewTask(Task task) { return tasks.renew(task); }
}
