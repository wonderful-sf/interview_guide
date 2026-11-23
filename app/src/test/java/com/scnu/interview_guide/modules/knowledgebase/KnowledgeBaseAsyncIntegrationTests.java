package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.infrastructure.redis.RedisService;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.listener.*;
import com.scnu.interview_guide.modules.knowledgebase.mapper.*;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorTaskService.Task;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.EmbeddingRequest;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

import static com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 真实 HTTP/Tika/MinIO/Redis/pgvector，只有远程 Embedding 使用本地 HTTP 替身。 */
@EnabledIfSystemProperty(named = "knowledgebase.async.integration", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.auth.shared-workspace-enabled=true",
        "app.rate-limit.enabled=false",
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.ai.providers-enabled=true", "app.storage.endpoint=http://127.0.0.1:${knowledgebase.test.storage-port}",
        "app.storage.access-key=kbtestadmin", "app.storage.secret-key=kbtestpassword", "app.storage.bucket=kb-async-tests"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class KnowledgeBaseAsyncIntegrationTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static HttpServer server;
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicBoolean FAIL = new AtomicBoolean();
    private static volatile CountDownLatch started = new CountDownLatch(1);
    private static volatile CountDownLatch release = new CountDownLatch(0);
    @LocalServerPort int port;
    @Autowired KnowledgeBaseVectorTaskService tasks;
    @Autowired KnowledgeBasePersistenceService persistence;
    @Autowired KnowledgeBaseVectorService vectors;
    @Autowired KnowledgeBaseMapper mapper;
    @Autowired KnowledgeBaseVectorMapper vectorMapper;
    @Autowired VectorizeStreamConsumer consumer;
    @Autowired VectorizeStreamProducer producer;
    @Autowired VectorizeRecoveryScheduler recovery;
    @Autowired StringRedisTemplate redis;
    @Autowired RedisService redisService;
    @Autowired JdbcTemplate jdbc;
    @Autowired LlmProviderConfigService providers;
    @Autowired S3Client s3;
    @Autowired AccountService testAccounts;
    private final AuthenticatedHttp http = new AuthenticatedHttp(() -> port, () -> testAccounts, AccountRole.ADMIN);
    private final Set<Long> ids = new HashSet<>();
    private String testModelBase;

    @DynamicPropertySource
    static void embedding(DynamicPropertyRegistry registry) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            CALLS.incrementAndGet();
            var request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            started.countDown();
            int code = 200;
            byte[] body;
            try {
                if (!release.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("test release timed out");
                if (FAIL.get()) throw new IllegalStateException("injected failure");
                List<Map<String, Object>> data = new ArrayList<>();
                for (int i = 0; i < request.path("input").size(); i++) {
                    float[] values = new float[1024]; values[0] = 1;
                    data.add(Map.of("object", "embedding", "index", i, "embedding", values));
                }
                body = JSON.writeValueAsBytes(Map.of("object", "list", "model", "test-embedding", "data", data,
                        "usage", Map.of("prompt_tokens", 1, "total_tokens", 1)));
            } catch (Exception error) {
                code = 500;
                body = "{\"error\":{\"message\":\"injected test failure\",\"type\":\"test\"}}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
            finally { exchange.close(); }
        });
        server.start();
        registry.add("app.ai.python.base-url", () -> System.getProperty("test.python-ai-url", "http://127.0.0.1:18102"));
        registry.add("app.ai.python.service-token", () -> System.getProperty("test.python-ai-token", "migration-test-token"));
        // 高优先级覆盖全套回归时的默认关闭配置。
        registry.add("app.knowledge-base.vectorization.enabled", () -> "true");
    }

    @BeforeAll
    void configureSyntheticEmbedding() {
        assertThat(System.getProperty("spring.datasource.url")).contains(":55439/");
        testModelBase = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        providers.saveEmbedding(new EmbeddingRequest(testModelBase, "test-embedding-key", "test-embedding"));
    }

    @BeforeEach void setup() throws Exception {
        assertThat(System.getProperty("spring.datasource.url")).contains(":55439/");
        assertThat(redis.getConnectionFactory()).isNotNull();
        // 隔离端口可能被Windows动态保留；仍只允许明确列出的测试映射，禁止日常6379。
        assertThat(System.getProperty("spring.data.redis.port")).isIn("56389", "16389");
        assertThat(Integer.getInteger("knowledgebase.test.storage-port")).isEqualTo(19010);
        consumer.stop();
        redis.delete(KB_VECTORIZE_STREAM_KEY);
        CALLS.set(0); FAIL.set(false); started = new CountDownLatch(1); release = new CountDownLatch(0);
        try { s3.headBucket(HeadBucketRequest.builder().bucket("kb-async-tests").build()); }
        catch (S3Exception error) {
            if (error.statusCode() != 404) throw error;
            s3.createBucket(CreateBucketRequest.builder().bucket("kb-async-tests").build());
        }
        consumer.start();
    }

    @AfterEach void cleanup() throws Exception {
        release.countDown();
        await(() -> streamSize() == 0);
        consumer.stop();
        for (var id : ids) if (mapper.selectById(id) != null) request("DELETE", "/" + id);
        vectorMapper.deleteAbandoned();
        redis.delete(KB_VECTORIZE_STREAM_KEY);
    }

    @AfterAll void stopServer() {
        if (server != null) server.stop(0);
        if (testModelBase != null) jdbc.update("DELETE FROM llm_embedding_settings WHERE id = 1 AND base_url = ?", testModelBase);
    }

    @Test void uploadReturnsWhileModelWaitsDuplicateDoesNotEnqueueAndHeartbeatProtectsTask() throws Exception {
        release = new CountDownLatch(1);
        String text = "Java事务保证数据一致性。" + UUID.randomUUID();
        var response = upload(text);
        assertThat(response.path("enqueueAccepted").asBoolean()).isTrue();
        long id = response.path("knowledgeBase").path("id").asLong();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(mapper.selectById(id).getVectorStatus()).isEqualTo("PROCESSING");
        assertThat(request("POST", "/" + id + "/revectorize").path("code").asInt()).isEqualTo(200);
        assertThat(upload(text).path("duplicate").asBoolean()).isTrue();
        jdbc.update("UPDATE knowledge_bases SET vector_updated_at=? WHERE id=?", LocalDateTime.now().minusMinutes(10), id);
        consumer.renewActiveTasks();
        recovery.recoverStuckTasks();
        assertThat(mapper.selectById(id).getVectorRecoveryCount()).isZero();
        release.countDown();
        await(() -> "COMPLETED".equals(mapper.selectById(id).getVectorStatus()) && streamSize() == 0);
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(mapper.selectById(id).getChunkCount()).isEqualTo(1);
        var detail = request("GET", "/" + id).path("data");
        assertThat(detail.has("vectorAttemptId")).isFalse();
        assertThat(detail.has("documentText")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store WHERE metadata->>'kb_id'=?",
                Integer.class, Long.toString(id))).isEqualTo(1);
    }

    @Test void modelFailureRetriesFourTimesThenManualRetrySucceeds() throws Exception {
        FAIL.set(true);
        long id = upload("向量化失败重试测试 " + UUID.randomUUID()).path("knowledgeBase").path("id").asLong();
        await(() -> "FAILED".equals(mapper.selectById(id).getVectorStatus()) && streamSize() == 0);
        assertThat(CALLS.get()).isEqualTo(4);
        assertThat(mapper.selectById(id).getVectorError()).doesNotContain("injected", "http", "key");
        FAIL.set(false);
        assertThat(request("POST", "/" + id + "/revectorize").path("code").asInt()).isEqualTo(200);
        await(() -> "COMPLETED".equals(mapper.selectById(id).getVectorStatus()) && streamSize() == 0);
        assertThat(CALLS.get()).isEqualTo(5);
    }

    @Test void recoveryRotatesExecutionTokenAndOldWorkerCannotActivateOrChangeState() {
        consumer.stop();
        long id = saved();
        Task old = tasks.prepare(id);
        assertThat(tasks.claim(old)).isTrue();
        age(id);
        var next = tasks.recover(LocalDateTime.now().minusMinutes(5), LocalDateTime.now().minusMinutes(5), 3).getFirst();
        assertThat(next.attemptId()).isNotEqualTo(old.attemptId());
        assertThat(tasks.claim(old)).isFalse();
        assertThat(tasks.renew(old)).isFalse();
        assertThat(tasks.fail(old, true)).isNull();
        tasks.enqueueFailed(old);
        assertThat(mapper.selectById(id).getVectorStatus()).isEqualTo("PENDING");
        assertThatThrownBy(() -> persistence.activateVectorJob(id, old.attemptId(), "stale-job", 0))
                .isInstanceOf(BusinessException.class);
        assertThat(tasks.claim(next)).isTrue();
        assertThat(vectors.vectorizeAndStore(id, next.attemptId())).isEqualTo(1);
        assertThat(mapper.selectById(id).getVectorStatus()).isEqualTo("COMPLETED");
        assertThatThrownBy(() -> vectors.vectorizeAndStore(id, old.attemptId())).isInstanceOf(BusinessException.class);
    }

    @Test void stalePendingRecoveryIsBoundedAndRevokedTemporaryChunksAreCollected() {
        consumer.stop();
        long id = saved();
        Task first = tasks.prepare(id);
        insertPending(first, "abandoned");
        assertThat(vectorMapper.deleteAbandoned()).isZero();
        for (int i = 0; i < 3; i++) {
            age(id);
            assertThat(tasks.recover(LocalDateTime.now().minusMinutes(5), LocalDateTime.now().minusMinutes(5), 3)).hasSize(1);
        }
        assertThat(vectorMapper.deleteAbandoned()).isEqualTo(1);
        age(id);
        assertThat(tasks.recover(LocalDateTime.now().minusMinutes(5), LocalDateTime.now().minusMinutes(5), 3)).isEmpty();
        assertThat(mapper.selectById(id).getVectorStatus()).isEqualTo("FAILED");
        assertThat(mapper.selectById(id).getVectorRecoveryCount()).isEqualTo(3);
        assertThat(tasks.prepare(id)).isNotNull();
        assertThat(mapper.selectById(id).getVectorRecoveryCount()).isZero();
    }

    @Test void malformedDuplicateAndOldMessagesAreAcknowledgedWithoutModelCalls() throws Exception {
        consumer.stop();
        long id = saved();
        Task old = tasks.prepare(id);
        tasks.enqueueFailed(old);
        Task current = tasks.prepare(id);
        redisService.streamAdd(KB_VECTORIZE_STREAM_KEY, Map.of("kbId", "bad", "attemptId", "bad"));
        producer.send(old, 0);
        producer.send(current, 0);
        producer.send(current, 0);
        consumer.start();
        await(() -> "COMPLETED".equals(mapper.selectById(id).getVectorStatus()) && streamSize() == 0);
        assertThat(CALLS.get()).isEqualTo(1);
    }

    @Test void sendFailureOnlyFailsCurrentPendingGeneration() {
        consumer.stop();
        long id = saved();
        Task old = tasks.prepare(id);
        var unavailable = mock(RedisService.class);
        when(unavailable.streamAdd(anyString(), anyMap())).thenThrow(new IllegalStateException("test unavailable"));
        var failedProducer = new VectorizeStreamProducer(unavailable, tasks);
        assertThat(failedProducer.send(old, 0)).isFalse();
        assertThat(mapper.selectById(id).getVectorStatus()).isEqualTo("FAILED");
        Task current = tasks.prepare(id);
        assertThat(failedProducer.send(old, 0)).isFalse();
        assertThat(mapper.selectById(id).getVectorAttemptId()).isEqualTo(current.attemptId());
        assertThat(mapper.selectById(id).getVectorStatus()).isEqualTo("PENDING");
    }

    @Test void deletionDuringEmbeddingCannotResurrectDocumentOrLeaveVectors() throws Exception {
        release = new CountDownLatch(1);
        long id = upload("删除执行中的文档 " + UUID.randomUUID()).path("knowledgeBase").path("id").asLong();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(request("DELETE", "/" + id).path("code").asInt()).isEqualTo(200);
        release.countDown();
        await(() -> streamSize() == 0);
        assertThat(mapper.selectById(id)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store WHERE metadata->>'source_kb_id'=?",
                Integer.class, Long.toString(id))).isZero();
    }

    @Test void recoveryDuringRemoteCallRejectsLateResultAndNewGenerationCompletes() throws Exception {
        release = new CountDownLatch(1);
        long id = upload("失联执行者保护 " + UUID.randomUUID()).path("knowledgeBase").path("id").asLong();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        String oldAttempt = mapper.selectById(id).getVectorAttemptId();
        age(id);
        recovery.recoverStuckTasks();
        assertThat(mapper.selectById(id).getVectorAttemptId()).isNotEqualTo(oldAttempt);
        release.countDown();
        await(() -> "COMPLETED".equals(mapper.selectById(id).getVectorStatus()) && streamSize() == 0);
        assertThat(CALLS.get()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store WHERE metadata->>'source_kb_id'=?",
                Integer.class, Long.toString(id))).isEqualTo(1);
    }

    private void insertPending(Task task, String job) {
        jdbc.update("INSERT INTO vector_store(id,content,metadata,embedding) VALUES (?::uuid,?,?::jsonb,?::vector)",
                UUID.randomUUID().toString(), "temporary", JSON.writeValueAsString(Map.of("kb_id", "pending:test",
                        "source_kb_id", task.kbId().toString(), "kb_vector_attempt_id", task.attemptId(), "kb_vector_job_id", job)),
                "[1," + "0,".repeat(1022) + "0]");
    }
    private void age(long id) {
        jdbc.update("UPDATE knowledge_bases SET vector_updated_at=? WHERE id=?", LocalDateTime.now().minusMinutes(10), id);
    }
    private long saved() {
        var entity = new KnowledgeBaseEntity();
        entity.setFileHash(UUID.randomUUID().toString()); entity.setName("异步测试"); entity.setOriginalFilename("async.txt");
        entity.setFileSize(100L); entity.setContentType("text/plain"); entity.setStorageKey("test/missing");
        entity.setStorageUrl("http://test.invalid"); entity.setDocumentText("Java事务保证数据一致性。"); entity.setTextLength(14);
        persistence.save(entity); ids.add(entity.getId()); return entity.getId();
    }
    private JsonNode upload(String text) throws Exception {
        String boundary = "kb-" + UUID.randomUUID();
        String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"async.txt\"\r\n"
                + "Content-Type: text/plain\r\n\r\n" + text + "\r\n--" + boundary + "--\r\n";
        var request = HttpRequest.newBuilder(uri("/upload")).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var response = JSON.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
        assertThat(response.path("code").asInt()).isEqualTo(200);
        var data = response.path("data"); ids.add(data.path("knowledgeBase").path("id").asLong()); return data;
    }
    private JsonNode request(String method, String path) throws Exception {
        return JSON.readTree(http.send(HttpRequest.newBuilder(uri(path)).method(method,
                HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).body());
    }
    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + "/api/knowledgebase" + path); }
    private long streamSize() { Long count = redis.opsForStream().size(KB_VECTORIZE_STREAM_KEY); return count == null ? 0 : count; }
    private void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(25);
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
