package com.scnu.interview_guide.infrastructure.redis;

import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** Redis Stream 基础操作；只负责消息读写，不包含简历业务。 */
@Service
@RequiredArgsConstructor
public class RedisService {
    private final StringRedisTemplate redisTemplate;

    /** 写入一条任务，返回 Redis 分配的消息编号。 */
    public RecordId streamAdd(String streamKey, Map<String, String> message) {
        RecordId id = redisTemplate.opsForStream().add(streamKey, message);
        if (id == null) throw new IllegalStateException("Redis 未接受任务消息");
        return id;
    }

    /** 从头创建消费组；MKSTREAM 允许首次启动时队列尚不存在。 */
    public void createStreamGroup(String streamKey, String groupName) {
        try {
            redisTemplate.execute((RedisCallback<Object>) connection -> connection.execute("XGROUP",
                    bytes("CREATE"), bytes(streamKey), bytes(groupName), bytes("0-0"), bytes("MKSTREAM")));
        } catch (RuntimeException error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause.getMessage() != null && cause.getMessage().contains("BUSYGROUP")) return;
            }
            throw error;
        }
    }

    /** 优先认领失联消费者的消息，没有可认领消息时阻塞读取新消息。 */
    @SuppressWarnings("unchecked") // Spring Data Redis 的 read 使用泛型可变参数，类型由 StringRedisTemplate 固定。
    public void streamConsumeMessages(String streamKey, String groupName, String consumerName,
                                      Duration pendingTimeout,
                                      java.util.function.Consumer<MapRecord<String, String, String>> processor) {
        var stream = redisTemplate.<String, String>opsForStream();
        var pending = stream.pending(streamKey, groupName, Range.unbounded(),
                AsyncTaskStreamConstants.PENDING_CLAIM_BATCH_SIZE);
        if (pending != null) {
            for (var message : pending) {
                if (message.getElapsedTimeSinceLastDelivery().compareTo(pendingTimeout) < 0) continue;
                var claimed = stream.claim(streamKey, groupName, consumerName, pendingTimeout, message.getId());
                if (claimed != null && !claimed.isEmpty()) {
                    claimed.forEach(processor);
                    return;
                }
            }
        }
        var records = stream.read(Consumer.from(groupName, consumerName),
                StreamReadOptions.empty().count(AsyncTaskStreamConstants.BATCH_SIZE)
                        .block(AsyncTaskStreamConstants.POLL_TIMEOUT),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed()));
        if (records != null) records.forEach(processor);
    }

    /** 确认后删除消息正文，未确认消息保留供失联恢复。 */
    public void streamAck(String streamKey, String groupName, RecordId messageId) {
        Long count = redisTemplate.opsForStream().acknowledge(streamKey, groupName, messageId);
        if (count != null && count > 0) redisTemplate.opsForStream().delete(streamKey, messageId);
    }

    private byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
