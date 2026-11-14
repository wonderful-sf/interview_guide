package com.scnu.interview_guide.infrastructure.redis;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.interview.dto.InterviewQuestionDTO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** 缓存不可变题目；可变进度和答案始终读取数据库，避免缓存覆盖已提交的答案。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewSessionCache {
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private static final String PREFIX = "interview:questions:";

    /** 读取题目缓存，缓存故障或失效时从数据库快照恢复。 */
    public List<InterviewQuestionDTO> questions(String sessionId, String persistedJson) {
        try {
            String cached = redis.opsForValue().get(PREFIX + sessionId);
            if (cached != null) return mapper.readValue(cached, new TypeReference<>() {});
        } catch (Exception e) {
            log.warn("面试缓存读取失败，改读数据库: {}", ErrorLogSanitizer.summarize(e));
        }
        try {
            List<InterviewQuestionDTO> questions = mapper.readValue(persistedJson, new TypeReference<>() {});
            try { redis.opsForValue().set(PREFIX + sessionId, persistedJson, Duration.ofHours(24)); }
            catch (RuntimeException e) { log.warn("面试缓存写入失败: {}", ErrorLogSanitizer.summarize(e)); }
            return questions;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取面试题目失败");
        }
    }

    /** 删除缓存不影响数据库删除的结果，缓存会自然过期。 */
    public void evict(String sessionId) {
        try { redis.delete(PREFIX + sessionId); }
        catch (RuntimeException e) { log.warn("面试缓存清理失败: {}", ErrorLogSanitizer.summarize(e)); }
    }

    /** 创建请求使用带持有者凭证的 Redis 锁，防止重复请求并行触发昂贵出题。 */
    public <T> T withCreationLock(String identity, Supplier<T> action) {
        String key = "interview:create:" + identity;
        String token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, Duration.ofMinutes(10)))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "面试正在创建，请稍后重试");
        }
        try { return action.get(); }
        finally {
            try {
                redis.execute(new DefaultRedisScript<>(
                        "if redis.call('get',KEYS[1]) == ARGV[1] then return redis.call('del',KEYS[1]) else return 0 end",
                        Long.class), List.of(key), token);
            } catch (RuntimeException e) { log.warn("创建锁释放失败，等待过期: {}", ErrorLogSanitizer.summarize(e)); }
        }
    }
}
