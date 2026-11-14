package com.scnu.interview_guide.common.async;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/** 与原项目一致的生产者模板：构造消息、发送，失败时交给业务更新状态。 */
@Slf4j
public abstract class AbstractStreamProducer<T> {
    private final RedisService redisService;

    protected AbstractStreamProducer(RedisService redisService) {
        this.redisService = redisService;
    }

    protected boolean sendTask(T payload) {
        try {
            var messageId = redisService.streamAdd(streamKey(), buildMessage(payload));
            log.info("{}任务已入队: {}, messageId={}", taskDisplayName(), payloadIdentifier(payload), messageId);
            return true;
        } catch (RuntimeException error) {
            log.error("{}任务入队失败: {}", taskDisplayName(), payloadIdentifier(payload),
                    ErrorLogSanitizer.forLogging(error));
            try {
                onSendFailed(payload);
            } catch (RuntimeException stateError) {
                log.error("入队失败后保存状态失败: {}", payloadIdentifier(payload),
                        ErrorLogSanitizer.forLogging(stateError));
            }
            return false;
        }
    }

    protected abstract String taskDisplayName();
    protected abstract String streamKey();
    protected abstract Map<String, String> buildMessage(T payload);
    protected abstract String payloadIdentifier(T payload);
    protected abstract void onSendFailed(T payload);
}
