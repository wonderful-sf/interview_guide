package com.scnu.interview_guide.config;

import com.scnu.interview_guide.common.model.AsyncTaskStatus;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.common.config.AsyncTaskConfig;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.service.ResumeGradingService;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import com.scnu.interview_guide.modules.resume.listener.AnalyzeStreamConsumer;
import com.scnu.interview_guide.modules.resume.listener.AnalyzeStreamProducer;
import com.scnu.interview_guide.modules.resume.listener.ResumeAnalysisRecoveryScheduler;
import com.scnu.interview_guide.modules.resume.service.ResumeAnalysisProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 显式指向一次性 Redis 容器，使用真实 Stream 验证投递、确认和恢复。 */
@EnabledIfSystemProperty(named = "resume.stream.integration", matches = "true")
@SpringBootTest(classes = ResumeStreamIntegrationTests.TestConfig.class, properties = {
        "spring.data.redis.port=${resume.test.redis-port}", "spring.data.redis.database=0",
        "app.resume.analysis.enabled=false"})
class ResumeStreamIntegrationTests {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"})
    @Import({AsyncTaskConfig.class, RedisService.class, AnalyzeStreamConsumer.class, AnalyzeStreamProducer.class,
            ResumeAnalysisRecoveryScheduler.class, ResumeAnalysisProperties.class})
    static class TestConfig {
    }

    @Autowired StringRedisTemplate redis;
    @Autowired RedisService redisService;
    @Autowired AnalyzeStreamProducer producer;
    @Autowired AnalyzeStreamConsumer consumer;
    @Autowired ResumeAnalysisProperties properties;
    @MockitoBean ResumePersistenceService persistence;
    @MockitoBean ResumeGradingService grading;

    @BeforeEach
    void setup() {
        consumer.stop();
        redis.delete(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY);
        reset(persistence, grading);
        properties.setProcessingTimeout(Duration.ofMillis(1));
        properties.setEnabled(true);
        when(persistence.recoverStaleAnalyses(any(), any(), anyInt())).thenReturn(List.of());
    }

    @AfterEach
    void cleanup() {
        consumer.stop();
        redis.delete(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY);
    }

    @Test
    void createsGroupConsumesAlreadyQueuedTaskAndAcknowledgesIt() throws Exception {
        prepareResume();
        when(persistence.claimAnalysis(eq(7L), anyString())).thenReturn(true);
        when(persistence.completeAnalysis(eq(7L), anyString(), any())).thenReturn(true);
        assertThat(producer.sendAnalyzeTask(7L)).isTrue();
        startSubscription();
        await(() -> redis.opsForStream().size(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY) == 0);
        verify(grading).analyzeResume(eq("合成正文"), anyString());
        assertThat(redis.opsForStream().pending(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY,
                AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME).getTotalPendingMessages()).isZero();
        consumer.start(); // 已启动时不创建第二条消费线程。
    }

    @Test
    void duplicateTaskAndMalformedMessageAreAcknowledgedWithoutAnalysis() throws Exception {
        when(persistence.claimAnalysis(eq(7L), anyString())).thenReturn(false);
        producer.sendAnalyzeTask(7L);
        redis.opsForStream().add(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY, java.util.Map.of("resumeId", "bad"));
        startSubscription();
        await(() -> redis.opsForStream().size(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY) == 0);
        verifyNoInteractions(grading);
    }

    @Test
    void retriesTransientFailureAndStopsAtConfiguredLimit() throws Exception {
        prepareResume();
        when(persistence.claimAnalysis(eq(7L), anyString())).thenReturn(true);
        when(grading.analyzeResume(anyString(), anyString())).thenThrow(new IllegalStateException("synthetic"));
        when(persistence.failAnalysis(eq(7L), anyString(), anyBoolean())).thenReturn(true);
        producer.sendAnalyzeTask(7L);
        startSubscription();
        await(() -> mockingDetails(grading).getInvocations().size() == 4
                && redis.opsForStream().size(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY) == 0);
        verify(persistence, times(3)).failAnalysis(eq(7L), anyString(), eq(true));
        verify(persistence).failAnalysis(eq(7L), anyString(), eq(false));
        verify(persistence, never()).completeAnalysis(anyLong(), anyString(), any());
    }

    @Test
    void renewsBlockedAnalysisAndStopsRenewingAfterCompletion() throws Exception {
        prepareResume();
        when(persistence.claimAnalysis(eq(7L), anyString())).thenReturn(true);
        when(persistence.renewAnalysis(eq(7L), anyString())).thenReturn(true);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(grading.analyzeResume(anyString(), anyString())).thenAnswer(call -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test wait expired");
            return new ResumeAnalysisResponse(0, new ResumeAnalysisResponse.ScoreDetail(0, 0, 0, 0, 0),
                    "合成结果", List.of(), List.of(), "正文");
        });
        try {
            producer.sendAnalyzeTask(7L);
            startSubscription();
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            consumer.renewActiveTasks();
            verify(persistence).renewAnalysis(eq(7L), anyString());
        } finally {
            release.countDown();
        }
        await(() -> redis.opsForStream().size(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY) == 0);
        consumer.stop(); // 等待 onMessage 的 finally 清理活跃执行权。
        consumer.renewActiveTasks();
        verify(persistence, times(1)).renewAnalysis(eq(7L), anyString());
    }

    @Test
    @SuppressWarnings("unchecked") // Spring Data Redis 的 read 使用泛型可变参数，类型由 StringRedisTemplate 固定。
    void claimsAbandonedPendingMessageAfterConsumerRestart() throws Exception {
        prepareResume();
        when(persistence.claimAnalysis(eq(7L), anyString())).thenReturn(true);
        producer.sendAnalyzeTask(7L);
        redis.opsForStream().createGroup(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY, ReadOffset.from("0-0"),
                AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME);
        redis.opsForStream().read(Consumer.from(AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME, "stopped-consumer"),
                StreamReadOptions.empty().count(1),
                StreamOffset.create(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY, ReadOffset.lastConsumed()));
        assertThat(redis.opsForStream().pending(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY,
                AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME).getTotalPendingMessages()).isEqualTo(1);
        Thread.sleep(10);
        redisService.streamConsumeMessages(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY,
                AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME, "replacement-consumer",
                properties.getProcessingTimeout(), consumer::onMessage);
        verify(grading).analyzeResume(eq("合成正文"), anyString());
        assertThat(redis.opsForStream().pending(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY,
                AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME).getTotalPendingMessages()).isZero();
    }

    private void prepareResume() {
        ResumeEntity resume = new ResumeEntity();
        resume.setId(7L);
        resume.setAnalyzeStatusEnum(AsyncTaskStatus.PENDING);
        resume.setResumeText("合成正文");
        when(persistence.findById(7L)).thenReturn(Optional.of(resume));
        when(grading.analyzeResume(anyString(), anyString())).thenReturn(new ResumeAnalysisResponse(0,
                new ResumeAnalysisResponse.ScoreDetail(0, 0, 0, 0, 0), "合成结果", List.of(), List.of(), "正文"));
    }

    private void startSubscription() {
        consumer.start();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(25);
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
