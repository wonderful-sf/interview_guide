package com.scnu.interview_guide.common.async;

import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 消费者模板：后台读取 → 条件领取 → 业务处理 → 完成或重试 → 确认消息。 */
@Slf4j
public abstract class AbstractStreamConsumer<T> {
    private final RedisService redisService;
    private final Map<RecordId, T> activeTasks = new ConcurrentHashMap<>();
    private volatile boolean running;
    private ExecutorService executor;

    protected AbstractStreamConsumer(RedisService redisService) {
        this.redisService = redisService;
    }

    /** 每个消费者使用一个后台线程，与原项目的逐条消费方式一致。 */
    @PostConstruct
    public synchronized void start() {
        if (!isEnabled() || (executor != null && !executor.isTerminated())) return;
        executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), task -> {
                    Thread thread = new Thread(task, threadName());
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        running = true;
        executor.submit(this::consumeLoop);
    }

    @PreDestroy
    public synchronized void stop() {
        running = false;
        if (executor == null) return;
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("{}消费者仍在结束外部调用", taskDisplayName());
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private void consumeLoop() {
        String consumerName = consumerPrefix() + UUID.randomUUID();
        boolean groupReady = false;
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                if (!groupReady) {
                    redisService.createStreamGroup(streamKey(), groupName());
                    groupReady = true;
                }
                redisService.streamConsumeMessages(streamKey(), groupName(), consumerName,
                        pendingTimeout(), this::onMessage);
            } catch (RuntimeException error) {
                if (!running || Thread.currentThread().isInterrupted()) break;
                groupReady = false;
                log.warn("{}队列暂不可用，稍后重连: {}", taskDisplayName(), ErrorLogSanitizer.summarize(error));
                try {
                    TimeUnit.SECONDS.sleep(1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /** 公共消息流程；子类只实现简历等具体业务步骤。 */
    public final void onMessage(MapRecord<String, String, String> message) {
        T payload;
        int retryCount;
        try {
            payload = parsePayload(message.getValue());
            retryCount = Integer.parseInt(message.getValue()
                    .getOrDefault(AsyncTaskStreamConstants.FIELD_RETRY_COUNT, "0"));
            if (payload == null || retryCount < 0 || retryCount > AsyncTaskStreamConstants.MAX_RETRY_COUNT) {
                throw new IllegalArgumentException("无效的任务消息");
            }
        } catch (RuntimeException error) {
            log.warn("丢弃无效的{}消息: messageId={}", taskDisplayName(), message.getId());
            ackMessage(message.getId());
            return;
        }

        boolean claimed = false;
        try {
            if (shouldSkip(payload)) {
                ackMessage(message.getId());
                return;
            }
            claimed = tryMarkProcessing(payload);
            if (!claimed) {
                ackMessage(message.getId());
                return;
            }
            activeTasks.put(message.getId(), payload);
            processBusiness(payload);
            markCompleted(payload);
            ackMessage(message.getId());
        } catch (RuntimeException error) {
            log.error("{}任务失败: {}", taskDisplayName(), payloadIdentifier(payload),
                    ErrorLogSanitizer.forLogging(error));
            // 领取结果不确定时不确认消息，等待重读或失联恢复。
            if (!claimed) return;
            try {
                if (retryCount < AsyncTaskStreamConstants.MAX_RETRY_COUNT) {
                    retryMessage(payload, retryCount + 1);
                } else {
                    markFailed(payload);
                }
                ackMessage(message.getId());
            } catch (RuntimeException stateError) {
                log.error("任务状态保存失败，保留未确认消息: {}", payloadIdentifier(payload),
                        ErrorLogSanitizer.forLogging(stateError));
            }
        } finally {
            activeTasks.remove(message.getId());
        }
    }

    /** 模型等待期间也续期，避免把仍在执行的任务当成失联任务。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000, scheduler = "asyncTaskScheduler")
    public void renewActiveTasks() {
        activeTasks.forEach((messageId, payload) -> {
            try {
                if (!renewTask(payload)) activeTasks.remove(messageId, payload);
            } catch (RuntimeException error) {
                log.warn("任务续期失败: {}, error={}", payloadIdentifier(payload), ErrorLogSanitizer.summarize(error));
            }
        });
    }

    private void ackMessage(RecordId messageId) {
        try {
            redisService.streamAck(streamKey(), groupName(), messageId);
        } catch (RuntimeException error) {
            log.warn("消息确认失败: messageId={}, error={}", messageId, ErrorLogSanitizer.summarize(error));
        }
    }

    protected abstract boolean isEnabled();
    protected abstract String taskDisplayName();
    protected abstract String streamKey();
    protected abstract String groupName();
    protected abstract String consumerPrefix();
    protected abstract String threadName();
    protected abstract Duration pendingTimeout();
    protected abstract T parsePayload(Map<String, String> data);
    protected abstract String payloadIdentifier(T payload);
    protected abstract boolean shouldSkip(T payload);
    protected abstract boolean tryMarkProcessing(T payload);
    protected abstract void processBusiness(T payload);
    protected abstract void markCompleted(T payload);
    protected abstract void markFailed(T payload);
    protected abstract void retryMessage(T payload, int retryCount);
    protected abstract boolean renewTask(T payload);
}
