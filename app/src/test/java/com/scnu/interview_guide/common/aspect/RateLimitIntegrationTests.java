package com.scnu.interview_guide.common.aspect;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.config.RateLimitProperties;
import com.scnu.interview_guide.common.exception.GlobalExceptionHandler;
import com.scnu.interview_guide.common.result.Result;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用独立 Redis 验证真实 Lua 原子性及 MVC/AOP/SSE 拒绝线路，不访问模型或日常数据。 */
@EnabledIfSystemProperty(named="ratelimit.integration", matches="true")
@SpringJUnitConfig(RateLimitIntegrationTests.Config.class)
@WebAppConfiguration
class RateLimitIntegrationTests {
    @Autowired WebApplicationContext context;
    @Autowired StringRedisTemplate redis;
    @Autowired RateLimitProperties properties;
    MockMvc mvc;
    static final AtomicInteger entered = new AtomicInteger();

    @BeforeEach void setup() {
        assertThat(System.getProperty("spring.data.redis.port")).isEqualTo("16389");
        cleanup(); entered.set(0); properties.setEnabled(true); properties.setTrustedProxies(List.of());
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }
    @AfterEach void cleanup() {
        // 只清理本组测试的限流命名空间，绝不 FLUSHDB。
        var keys=redis.keys("ratelimit:*"); if(keys!=null&&!keys.isEmpty()) redis.delete(keys);
    }

    @Test void allRulesPassTogetherAndDeniedIpDoesNotSpendGlobalQuota() throws Exception {
        assertThat(call("multi","10.0.0.1")).isEqualTo(200);
        assertThat(call("multi","10.0.0.1")).isEqualTo(8001);
        assertThat(call("multi","10.0.0.2")).isEqualTo(200);
        assertThat(call("multi","10.0.0.3")).isEqualTo(200);
        assertThat(call("multi","10.0.0.4")).isEqualTo(8001);
        assertThat(entered).hasValue(3);
    }

    @Test void concurrentRequestsCannotOversellGlobalQuota() throws Exception {
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var ready=new CountDownLatch(25);var start=new CountDownLatch(1);
            var futures=new java.util.ArrayList<Future<Integer>>();
            for(int i=0;i<25;i++) futures.add(executor.submit(() -> {
                ready.countDown(); assertThat(start.await(5,TimeUnit.SECONDS)).isTrue();return call("concurrent","10.0.0.1");
            }));
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();start.countDown();
            int accepted=0,rejected=0;
            for(var future:futures) {int code=future.get(10,TimeUnit.SECONDS);if(code==200) accepted++;else if(code==8001) rejected++;}
            assertThat(accepted).isEqualTo(7);assertThat(rejected).isEqualTo(18);assertThat(entered).hasValue(7);
        }
    }

    @Test void expiredWindowRecoversAndKeysHaveBoundedTtl() throws Exception {
        assertThat(call("short","10.0.0.1")).isEqualTo(200);
        String key=redis.keys("ratelimit:*").iterator().next();
        assertThat(redis.getExpire(key,TimeUnit.MILLISECONDS)).isBetween(1L,300L);
        assertThat(call("short","10.0.0.1")).isEqualTo(8001);
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(call("short","10.0.0.1")).isEqualTo(200));
        assertThat(entered).hasValue(2);
    }

    @Test void untrustedForwardedHeadersCannotBypassIpRule() throws Exception {
        mvc.perform(get("/limit/ip").header("X-Real-IP","1.1.1.1").header("X-Forwarded-For","1.1.1.1"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/limit/ip").header("X-Real-IP","2.2.2.2").header("X-Forwarded-For","2.2.2.2"))
                .andExpect(jsonPath("$.code").value(8001));
    }

    @Test void trustedProxyUsesOnlyValidOverwrittenRealIp() throws Exception {
        properties.setTrustedProxies(List.of("127.0.0.1"));
        mvc.perform(get("/limit/ip").header("X-Real-IP","::1")).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/limit/ip").header("X-Real-IP","0:0:0:0:0:0:0:1")).andExpect(jsonPath("$.code").value(8001));
        mvc.perform(get("/limit/ip").header("X-Real-IP","1.1.1.1")).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/limit/ip").header("X-Real-IP","hostname.invalid")).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/limit/ip").header("X-Real-IP","garbage")).andExpect(jsonPath("$.code").value(8001));
    }

    @Test void scriptCacheLossAutomaticallyRecovers() throws Exception {
        assertThat(call("concurrent","10.0.0.1")).isEqualTo(200);
        try(var connection=redis.getConnectionFactory().getConnection()) {connection.scriptingCommands().scriptFlush();}
        assertThat(call("concurrent","10.0.0.1")).isEqualTo(200);
    }

    @Test void offSwitchDoesNotCreateRedisKeys() throws Exception {
        properties.setEnabled(false);
        for(int i=0;i<3;i++) assertThat(call("ip","10.0.0.1")).isEqualTo(200);
        assertThat(redis.keys("ratelimit:*")).isEmpty();assertThat(entered).hasValue(3);
    }

    @Test void jsonRejectionPreservesProtocolAndSkipsBusiness() throws Exception {
        call("ip","127.0.0.1");
        mvc.perform(get("/limit/ip")).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(8001))
                .andExpect(jsonPath("$.message").value("请求过于频繁，请稍后再试"));
        assertThat(entered).hasValue(1);
    }

    @Test void streamRejectionIsReadableBeforeStreamStarts() throws Exception {
        var first=mvc.perform(get("/limit/stream").accept(MediaType.TEXT_EVENT_STREAM)).andReturn();
        if(first.getRequest().isAsyncStarted()) mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(first));
        mvc.perform(get("/limit/stream").accept(MediaType.TEXT_EVENT_STREAM)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(8001));
        assertThat(entered).hasValue(1);
    }

    @Test void redisScriptFailureDoesNotEnterBusinessOrPretendToBeRateRejection() throws Exception {
        call("ip","10.0.0.1");String key=redis.keys("ratelimit:*").iterator().next();
        redis.delete(key);redis.opsForValue().set(key,"wrong-key-type");
        assertThat(call("ip","10.0.0.1")).isEqualTo(500);assertThat(entered).hasValue(1);
    }

    private int call(String path,String ip) throws Exception {
        var result=mvc.perform(get("/limit/"+path).with(request -> {request.setRemoteAddr(ip);return request;})).andReturn();
        return new tools.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsString()).path("code").asInt();
    }

    @Configuration
    @EnableWebMvc
    @EnableAspectJAutoProxy(proxyTargetClass=true)
    static class Config {
        @Bean LettuceConnectionFactory connection() {return new LettuceConnectionFactory("127.0.0.1",16389);}
        @Bean StringRedisTemplate redis(LettuceConnectionFactory connection) {return new StringRedisTemplate(connection);}
        @Bean RateLimitProperties properties() {return new RateLimitProperties();}
        @Bean RateLimitAspect limiter(StringRedisTemplate redis,RateLimitProperties props) {return new RateLimitAspect(redis,props);}
        @Bean LimitController controller() {return new LimitController();}
        @Bean GlobalExceptionHandler advice() {return new GlobalExceptionHandler();}
    }
    @RestController
    static class LimitController {
        @GetMapping("/limit/multi")
        @RateLimit(count=3,interval=10)
        @RateLimit(dimension=RateLimit.Dimension.IP,count=1,interval=10)
        public Result<Void> multi() {entered.incrementAndGet();return Result.success();}
        @GetMapping("/limit/concurrent") @RateLimit(count=7,interval=10)
        public Result<Void> concurrent() {entered.incrementAndGet();return Result.success();}
        @GetMapping("/limit/short") @RateLimit(count=1,interval=300,timeUnit=TimeUnit.MILLISECONDS)
        public Result<Void> shortWindow() {entered.incrementAndGet();return Result.success();}
        @GetMapping("/limit/ip") @RateLimit(dimension=RateLimit.Dimension.IP,count=1,interval=10)
        public Result<Void> ip() {entered.incrementAndGet();return Result.success();}
        @GetMapping(value="/limit/stream",produces=MediaType.TEXT_EVENT_STREAM_VALUE) @RateLimit(count=1,interval=10)
        public Flux<ServerSentEvent<String>> stream() {entered.incrementAndGet();return Flux.just(ServerSentEvent.builder("hello").build());}
    }
}
