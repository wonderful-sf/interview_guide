package com.scnu.interview_guide.modules.llmprovider;

import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.knowledgebase.listener.*;
import com.scnu.interview_guide.modules.llmprovider.service.*;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.*;
import com.scnu.interview_guide.modules.interview.service.*;
import com.scnu.interview_guide.modules.interviewschedule.service.InterviewParseService;
import com.scnu.interview_guide.modules.resume.service.ResumeGradingService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient.TextResult;
import tools.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static org.assertj.core.api.Assertions.*;
import static com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants.*;

/** 真实HTTP/数据库/pgvector及SDK请求；本地HTTP替身捕获模型与认证，绝不访问付费服务。 */
@EnabledIfSystemProperty(named="provider.integration",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "app.auth.shared-workspace-enabled=false",
        "app.rate-limit.enabled=false","app.ai.rag.rewrite.enabled=false",
        "app.resume.analysis.enabled=false","app.interview.evaluation.enabled=false",
        "app.knowledge-base.vectorization.enabled=false","app.knowledge-base.question-generation.enabled=false",
        "app.storage.access-key=test-access","app.storage.secret-key=test-secret"})
class LlmProviderIntegrationTests {
    static HttpServer server;
    static final ObjectMapper JSON=new ObjectMapper();
    static final String DOCUMENT_TEXT = "事务笔记。数据库事务保证原子性、一致性、隔离性与持久性。提交时保存结果，发生异常则回滚。".repeat(4);
    static final List<JsonNode> requests=new CopyOnWriteArrayList<>();
    static final List<String> authorizations=new CopyOnWriteArrayList<>();
    static volatile CountDownLatch embeddingStarted=new CountDownLatch(0),embeddingRelease=new CountDownLatch(0);
    static String base;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());server.createContext("/v1/", exchange -> {
            try {
                var body=JSON.readTree(exchange.getRequestBody().readAllBytes());requests.add(body);
                authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
                String model=body.path("model").asString();byte[] response;
                if(exchange.getRequestURI().getPath().endsWith("embeddings")) {
                    embeddingStarted.countDown();if(!embeddingRelease.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
                    var data=new ArrayList<Map<String,Object>>();
                    for(int i=0;i<body.path("input").size();i++) {float[] v=new float[model.equals("bad-vector") ? 8 : 1024];v[0]=1;data.add(Map.of("object","embedding","index",i,"embedding",v));}
                    response=JSON.writeValueAsBytes(Map.of("model",model,"object","list","data",data,"usage",Map.of("prompt_tokens",1,"total_tokens",1)));
                } else if(model.equals("bad-model")) {
                    response="private-upstream-key-should-not-leak".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(401,response.length);exchange.getResponseBody().write(response);return;
                } else if(body.path("stream").asBoolean()) {
                    response=("data: "+JSON.writeValueAsString(Map.of("id","stream","created",1,"model",model,"object","chat.completion.chunk",
                            "choices",List.of(Map.of("index",0,"delta",Map.of("role","assistant","content",model)))))+"\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","text/event-stream");
                } else {
                    var properties = outputProperties(body);
                    String system = systemMessage(body);
                    String content = model;
                    if (properties.has("grades")) {
                        var grades = new ArrayList<Map<String, Object>>();
                        for (var document : userPayload(body).path("documents")) {
                            String id = document.path("id").asString();
                            UUID.fromString(id);
                            grades.add(Map.of("id", id, "relevant", true, "reason", "测试事务资料支持问题"));
                        }
                        content = JSON.writeValueAsString(Map.of("grades", grades));
                    } else if (system.contains("你是知识库检索查询改写器") || system.contains("你是知识库检索修正器")) {
                        content = userPayload(body).path("question").asString();
                    } else if (properties.has("questionEvaluations")) {
                        content = JSON.writeValueAsString(Map.of("overallFeedback", "本地评估", "strengths", List.of("清楚"),
                                "improvements", List.of("补充边界"), "questionEvaluations", List.of(Map.of("questionIndex", 0,
                                        "score", 75, "feedback", "回答正确", "referenceAnswer", "替身答案", "keyPoints", List.of("要点")))));
                    } else if (properties.has("overallScore")) {
                        content = Files.readString(Path.of("..", "contracts", "ai", "examples", "resume-analysis-response.json"));
                    } else if (properties.has("companyName")) {
                        content = JSON.writeValueAsString(Map.of("companyName", "合成公司", "position", "Java开发",
                                "interviewTime", "2026-12-01T14:00:00", "interviewType", "VIDEO", "roundNumber", 2));
                    } else if (properties.has("categories")) {
                        content = JSON.writeValueAsString(Map.of("categories", List.of(Map.of("label", model))));
                    } else if (properties.has("questions")) {
                        content = JSON.writeValueAsString(Map.of("questions", List.of(Map.of("category", "事务",
                                "question", "请解释事务原子性", "referenceAnswer", "全部成功或全部失败",
                                "keyPoints", List.of("原子性"), "scoringRubric", "答出要点", "followUps", List.of()))));
                    } else if (properties.has("answer")) {
                        content = JSON.writeValueAsString(Map.of("answer", model));
                    }
                    response=JSON.writeValueAsBytes(Map.of("id","provider-test","created",1,"object","chat.completion","model",model,
                            "choices",List.of(Map.of("index",0,"message",Map.of("role","assistant","content",content),"finish_reason","stop"))));
                }
                if(!body.path("stream").asBoolean()) exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);
            } catch(InterruptedException error) {Thread.currentThread().interrupt();}
            finally {exchange.close();}
        });server.start();base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
        r.add("app.ai.providers-enabled", () -> true);
        r.add("app.embedding.enabled", () -> false);
        r.add("app.ai.python.base-url", () -> System.getProperty("test.python-ai-url", "http://127.0.0.1:18102"));
    }
    @LocalServerPort int port;
    @Autowired LlmProviderConfigService config;
    @Autowired PythonAiClient pythonAi;
    @Autowired KnowledgeBaseVectorService search;
    @Autowired KnowledgeBasePersistenceService documents;
    @Autowired InterviewPersistenceService interviews;
    @Autowired AnswerEvaluationService evaluation;
    @Autowired InterviewQuestionService interviewQuestions;
    @Autowired InterviewParseService invite;
    @Autowired ResumeGradingService resume;
    @Autowired QuestionGenerationService generationSubmission;
    @Autowired QuestionGenerationProperties generationProperties;
    @Autowired QuestionGenStreamConsumer generationConsumer;
    @Autowired VectorizeStreamConsumer vectorConsumer;
    @Autowired KnowledgeBaseVectorizationProperties vectorProperties;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService testAccounts;

    private final AuthenticatedHttp admin = new AuthenticatedHttp(() -> port, () -> testAccounts, AccountRole.ADMIN);
    private final AuthenticatedHttp hr = new AuthenticatedHttp(() -> port, () -> testAccounts, AccountRole.HR);
    private final AuthenticatedHttp candidate = new AuthenticatedHttp(() -> port, () -> testAccounts, AccountRole.CANDIDATE);
    private final List<Long> kbIds = new ArrayList<>();
    private final List<Long> chatIds = new ArrayList<>();

    @BeforeEach void setup() {
        assertThat(System.getProperty("spring.datasource.url")).contains(":55439/");
        assertThat(System.getProperty("spring.data.redis.port")).isEqualTo("16389");
        requests.clear();
        authorizations.clear();
        embeddingStarted = new CountDownLatch(0);
        embeddingRelease = new CountDownLatch(0);
    }

    @AfterEach void cleanup() {
        embeddingRelease.countDown();
        generationConsumer.stop();
        generationProperties.setEnabled(false);
        vectorConsumer.stop();
        vectorProperties.setEnabled(false);
        redis.delete(List.of(KB_QUESTION_GEN_STREAM_KEY, KB_VECTORIZE_STREAM_KEY));
        for (long id : chatIds) jdbc.update("DELETE FROM rag_chat_sessions WHERE id=?", id);
        for (long id : kbIds) documents.deleteRecord(id);
        jdbc.update("UPDATE llm_global_settings SET default_chat_provider_id=NULL WHERE default_chat_provider_id LIKE 'test-%'");
        jdbc.update("DELETE FROM llm_providers WHERE id LIKE 'test-%'");
        jdbc.update("DELETE FROM llm_embedding_settings WHERE id=1");
    }

    @AfterAll static void stop() { if (server != null) server.stop(0); }

    @Test void httpCrudMasksAndEncryptsKeysAndPartialUpdatePreservesSecret() throws Exception {
        var body = Map.of("id", "test-crud", "baseUrl", base, "apiKey", "test-provider-key", "model", "model-A");
        assertCode(api("POST", "", body), 200);
        assertCode(api("POST", "", body), 11002);
        assertThat(api("GET", "/default-provider", null).path("data").path("defaultProvider").asString()).isEqualTo("test-crud");
        String cipher = jdbc.queryForObject("SELECT api_key_ciphertext FROM llm_providers WHERE id='test-crud'", String.class);
        String result = api("GET", "/test-crud", null).toString();
        assertThat(cipher).doesNotContain("test-provider-key");
        assertThat(result).contains("********").doesNotContain("test-provider-key", cipher, "apiKeyNonce");
        assertCode(api("PUT", "/test-crud", Map.of("model", "model-B")), 200);
        assertThat(config.testProvider("test-crud").success()).isTrue();
        assertCode(api("PUT", "/test-crud", Map.of("apiKey", " ")), 400);
        create("test-alternative", "model-C");
        config.updateDefaultProvider(new DefaultProvider("test-alternative"));
        assertCode(api("DELETE", "/test-crud", null), 200);
        assertCode(api("GET", "/test-crud", null), 11001);
    }

    @Test void defaultsRouteSynchronousStructuredAndStreamingRequests() throws Exception {
        create("test-A", "model-A");
        create("test-B", "model-B");
        var input = Map.of("context", "合成资料", "question", "hello", "history", List.of());
        assertThat(pythonAi.generate("knowledge-answer", input, TextResult.class).text()).isEqualTo("model-A");
        var jd = pythonAi.generate("interview-jd", Map.of("jobDescription", "合成职位", "references", ""), JsonNode.class);
        assertThat(jd.path("categories").get(0).path("label").asString()).isEqualTo("model-A");
        assertThat(requests.getLast().path("response_format").path("type").asString()).isEqualTo("json_schema");
        assertThat(outputProperties(requests.getLast()).has("categories")).isTrue();
        assertCode(api("PUT", "/default-provider", Map.of("defaultProvider", "test-B")), 200);
        assertThat(pythonAi.streamKnowledgeAnswer(input).collectList().block(Duration.ofSeconds(10))).containsExactly("model-B");
        assertCode(api("DELETE", "/test-B", null), 11007);
        config.updateProvider("test-B", new UpdateRequest(null, null, "model-C", 0.7));
        assertThat(pythonAi.generate("knowledge-answer", input, TextResult.class).text()).isEqualTo("model-C");
        assertThat(requests.getLast().path("temperature").asDouble()).isEqualTo(0.7);
        assertCode(api("PUT", "/default-provider", Map.of("defaultProvider", "missing")), 11001);
    }

    @Test void pythonCanUseTheExistingJavaAesGcmCiphertext() throws Exception {
        var master = System.getenv("APP_AI_CONFIG_ENCRYPTION_KEY");
        assertThat(master).as("isolated test encryption key").startsWith("migration-test-");
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] nonce = new byte[12];
        new java.security.SecureRandom().nextBytes(nonce);
        byte[] key = MessageDigest.getInstance("SHA-256").digest(master.getBytes(StandardCharsets.UTF_8));
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        byte[] encrypted = cipher.doFinal("legacy-fixture-key".getBytes(StandardCharsets.UTF_8));
        var base64 = Base64.getEncoder();
        jdbc.update("""
                INSERT INTO llm_providers (id, base_url, api_key_nonce, api_key_ciphertext, model)
                VALUES ('test-legacy-ciphertext', ?, ?, ?, 'legacy-model')
                """, base, base64.encodeToString(nonce), base64.encodeToString(encrypted));
        assertThat(config.testProvider("test-legacy-ciphertext").success()).isTrue();
        assertThat(authorizations).containsExactly("Bearer legacy-fixture-key");
        assertThat(config.getProvider("test-legacy-ciphertext").maskedApiKey()).isEqualTo("********");
    }

    @Test void schedulingInterviewQuestionsAndResumeGradingUseSavedDefaultThroughPython() {
        create("test-business", "business-model");
        var parsed = invite.parse("合成公司邀请你面试 Java 开发岗位");
        assertThat(parsed.getSuccess()).isTrue();
        assertThat(parsed.getData().getRoundNumber()).isEqualTo(2);
        var questions = interviewQuestions.generateQuestionsBySkill("java-backend", "mid", null, 1, List.of(), null, null);
        assertThat(questions.getFirst().question()).isEqualTo("请解释事务原子性");
        var grading = resume.analyzeResume("合成简历正文", "synthetic-attempt");
        assertThat(grading.overallScore()).isEqualTo(72);
        assertThat(grading.originalText()).isEqualTo("合成简历正文");
        assertThat(requests).hasSize(3).allSatisfy(body -> assertThat(body.path("model").asString()).isEqualTo("business-model"));
        assertThat(authorizations).containsOnly("Bearer test-provider-key");
    }

    @Test void embeddingSeparatelyValidatesConnectionAndDoesNotExposeKeys() throws Exception {
        for (String url : List.of("file:///tmp/test", "http://secret@localhost/v1", "http://localhost/v1?key=secret")) {
            assertCode(api("POST", "", Map.of("id", "test-invalid", "baseUrl", url, "apiKey", "test-key", "model", "model")), 400);
        }
        create("test-bad", "bad-model");
        var result = api("POST", "/test-bad/test", null);
        assertThat(result.path("data").path("success").asBoolean()).isFalse();
        assertThat(result.toString()).contains("HTTP 401").doesNotContain("private-upstream-key", "test-provider-key");
        assertCode(api("PUT", "/embedding/config", Map.of("baseUrl", base, "model", "bad-vector", "apiKey", "vector-secret")), 200);
        assertThat(api("POST", "/embedding/config/test", null).path("data").path("success").asBoolean()).isFalse();
        assertCode(api("PUT", "/embedding/config", Map.of("baseUrl", base, "model", "vector-A")), 200);
        assertThat(api("POST", "/embedding/config/test", null).path("data").path("success").asBoolean()).isTrue();
        assertThat(api("GET", "/embedding/config", null).toString()).contains("********", "1024").doesNotContain("vector-secret");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_embedding_settings", Integer.class)).isEqualTo(1);
        assertThat(api("GET", "/default-provider", null).path("data").path("defaultProvider").asString()).isEqualTo("test-bad");
    }

    @Test void existingInterviewUsesCurrentPlatformDefaultForEvaluation() {
        create("test-evaluate", "evaluation-model");
        var question = com.scnu.interview_guide.modules.interview.dto.InterviewQuestionDTO.fromQuestionBank(
                0, "事务问题", "MYSQL", "MySQL", "事务", "题库标准答案", List.of("原子性"), "按要点评分", "来源");
        var session = interviews.createFromQuestions(List.of(question), "knowledge-base", "mid", 9999L, "MySQL", null);
        try {
            var report = evaluation.evaluateInterview(session.getSessionId(), "", List.of(question), "knowledge-base");
            assertThat(requests.getLast().path("model").asString()).isEqualTo("evaluation-model");
            assertThat(report.referenceAnswers().getFirst().referenceAnswer()).isEqualTo("题库标准答案");
        } finally { interviews.delete(session.getSessionId()); }
    }

    @Test void queuedQuestionGenerationUsesThePlatformDefault() throws Exception {
        create("test-generate", "generation-model");
        setEmbedding("vector-A");
        long id = indexedDocument();
        generationProperties.setEnabled(true);
        generationConsumer.start();
        var request = new com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.GenerateRequest("mid", 1, 0, 1);
        generationSubmission.submit(id, request);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!generationSubmission.getStatus(id).questionGenStatus().equals("COMPLETED") && System.nanoTime() < until) Thread.sleep(50);
        assertThat(generationSubmission.getStatus(id).questionGenStatus()).isEqualTo("COMPLETED");
        assertThat(requests.stream().filter(body -> outputProperties(body).has("questions"))
                .map(body -> body.path("model").asString()).toList()).containsExactly("generation-model");
        assertThat(requests.stream().filter(body -> body.path("messages").isArray())
                .map(body -> body.path("model").asString()).toList()).isNotEmpty().containsOnly("generation-model");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_base_questions WHERE knowledge_base_id=?", Integer.class, id))
                .isEqualTo(1);
    }

    @Test void switchingEmbeddingRebuildsExistingDocumentsAndPreservesVectorsOnKeyRotation() throws Exception {
        create("test-vector-search", "retrieval-model");
        setEmbedding("vector-A");
        long id = indexedDocument();
        assertThat(search.similaritySearch("事务", List.of(id), 3, 0.2)).hasSize(1);
        config.saveEmbedding(new EmbeddingRequest(base, "new-test-key", "vector-A"));
        assertThat(vectorStatus(id)).isEqualTo("COMPLETED");
        vectorProperties.setEnabled(true);
        assertCode(api("PUT", "/embedding/config", Map.of("baseUrl", base, "model", "vector-B")), 200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store", Integer.class)).isZero();
        assertThat(vectorStatus(id)).isEqualTo("PENDING");
        assertCode(api("PUT", "/embedding/config", Map.of("baseUrl", base, "model", "vector-C")), 400);
        assertThat(config.getEmbedding().model()).isEqualTo("vector-B");
        vectorConsumer.start();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(16);
        while (!"COMPLETED".equals(vectorStatus(id)) && System.nanoTime() < until) Thread.sleep(50);
        assertThat(vectorStatus(id)).isEqualTo("COMPLETED");
        assertThat(search.similaritySearch("事务", List.of(id), 3, 0.2)).hasSize(1);
        assertThat(requests.stream().filter(body -> body.has("input")).toList().getLast().path("model").asString()).isEqualTo("vector-B");
        assertThat(requests.stream().filter(body -> outputProperties(body).has("grades")).toList()).hasSize(2);
        assertThat(config.testEmbedding().success()).isTrue();
    }

    @Test void switchWaitsForWholeQueryBeforeInvalidatingOldSpace() throws Exception {
        create("test-vector-lock", "retrieval-model");
        setEmbedding("vector-A");
        long id = indexedDocument();
        embeddingStarted = new CountDownLatch(1);
        embeddingRelease = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var query = executor.submit(() -> search.similaritySearch("事务", List.of(id), 2, 0.2));
            assertThat(embeddingStarted.await(5, TimeUnit.SECONDS)).isTrue();
            var switchStarted = new CountDownLatch(1);
            var change = executor.submit(() -> { switchStarted.countDown(); setEmbedding("vector-B"); });
            assertThat(switchStarted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> change.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            embeddingRelease.countDown();
            assertThat(query.get(5, TimeUnit.SECONDS)).hasSize(1);
            change.get(5, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM vector_store", Integer.class)).isZero();
            assertThat(vectorStatus(id)).isEqualTo("NOT_INDEXED");
        } finally { embeddingRelease.countDown(); }
    }

    @Test void candidateDocumentsAreReadOnlyHrIsDeniedAndChatsBelongToTheirAccounts() throws Exception {
        create("test-shared", "platform-chat");
        setEmbedding("platform-vector");
        long id = indexedDocument();
        String document = "/api/knowledgebase/" + id;
        String sessions = "/api/rag-chat/sessions";
        assertCode(call(admin, "PUT", document + "/category", Map.of("category", "事务")), 200);
        assertCode(call(hr, "GET", "/api/knowledgebase/search?keyword=provider", null), 403);
        assertCode(call(hr, "GET", document + "/text", null), 403);
        assertCode(call(hr, "POST", sessions, Map.of("knowledgeBaseIds", List.of(id))), 403);
        for (var user : List.of(hr, candidate)) {
            assertCode(call(user, "GET", "/api/llm-provider/list", null), 403);
            assertCode(call(user, "PUT", "/api/llm-provider/embedding/config", Map.of("baseUrl", base, "model", "x")), 403);
            assertCode(call(user, "POST", "/api/knowledgebase/upload", null), 403);
            assertCode(call(user, "PUT", document + "/category", Map.of("category", "x")), 403);
            assertCode(call(user, "POST", document + "/revectorize", null), 403);
            assertCode(call(user, "POST", document + "/questions/generate", Map.of()), 403);
            assertCode(call(user, "DELETE", document, null), 403);
        }
        for (var user : List.of(admin, candidate)) {
            var listed = call(user, "GET", "/api/knowledgebase/search?keyword=provider", null);
            assertCode(listed, 200);
            assertThat(listed.path("data").isArray()).as(listed.toString()).isTrue();
            assertThat(listed.path("data").size()).as(listed.toString()).isEqualTo(1);
            assertThat(listed.path("data").get(0).path("id").asLong()).isEqualTo(id);
            assertThat(call(user, "GET", document + "/text", null).path("data").asString()).isEqualTo(DOCUMENT_TEXT);
        }

        long adminSession = call(admin, "POST", sessions, Map.of("knowledgeBaseIds", List.of(id))).path("data").path("id").asLong();
        assertThat(adminSession).isPositive();
        chatIds.add(adminSession);
        String adminPath = sessions + "/" + adminSession;
        assertThat(call(candidate, "GET", sessions, null).path("data").size()).isZero();
        assertCode(call(candidate, "GET", adminPath, null), 404);
        assertCode(call(candidate, "PUT", adminPath + "/pin", null), 404);
        assertCode(call(candidate, "POST", adminPath + "/messages/cancel", null), 404);
        assertCode(call(candidate, "DELETE", adminPath, null), 404);

        long candidateSession = call(candidate, "POST", sessions, Map.of("knowledgeBaseIds", List.of(id))).path("data").path("id").asLong();
        assertThat(candidateSession).isPositive();
        chatIds.add(candidateSession);
        assertCode(call(admin, "GET", sessions + "/" + candidateSession, null), 404);
        for (var account : Map.of(admin, adminSession, candidate, candidateSession).entrySet()) {
            var response = account.getKey().send(request("POST", sessions + "/" + account.getValue() + "/messages/stream", Map.of("question", "事务是什么")),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("platform-chat");
        }
    }

    private static String systemMessage(JsonNode request) {
        for (var message : request.path("messages")) {
            if ("system".equals(message.path("role").asString())) return message.path("content").asString();
        }
        return "";
    }

    /** 只按输出格式分派，不用用户资料中的 questions/answer 等单词猜测任务。 */
    private static JsonNode outputProperties(JsonNode request) {
        var schema = request.path("response_format").path("json_schema").path("schema");
        if (schema.isObject()) return schema.path("properties");
        String fence = Character.toString(96).repeat(3);
        for (var message : request.path("messages")) {
            String content = message.path("content").asString();
            int end = content.lastIndexOf(fence);
            int start = end < 0 ? -1 : content.lastIndexOf(fence, end - 1);
            if (start < 0) continue;
            String fenced = content.substring(start + 3, end).trim();
            if (fenced.startsWith("json")) fenced = fenced.substring(4).trim();
            if (fenced.startsWith("{")) {
                var properties = JSON.readTree(fenced).path("properties");
                if (properties.isObject()) return properties;
            }
        }
        return JSON.createObjectNode();
    }

    private static JsonNode userPayload(JsonNode request) {
        for (var message : request.path("messages")) {
            String content = message.path("content").asString().stripLeading();
            if ("user".equals(message.path("role").asString()) && content.startsWith("{")) {
                int instructions = content.indexOf("\n\n");
                return JSON.readTree(instructions < 0 ? content : content.substring(0, instructions));
            }
        }
        throw new IllegalArgumentException("CRAG test request is missing its JSON payload");
    }

    private String vectorStatus(long id) {
        return jdbc.queryForObject("SELECT vector_status FROM knowledge_bases WHERE id=?", String.class, id);
    }

    private void create(String id, String model) {
        config.createProvider(new CreateRequest(id, base, "test-provider-key", model, 0.2));
    }

    private void setEmbedding(String model) {
        config.saveEmbedding(new EmbeddingRequest(base, "test-vector-key", model));
    }

    private long indexedDocument() {
        var document = new KnowledgeBaseEntity();
        document.setFileHash(UUID.randomUUID().toString());
        document.setName("provider test");
        document.setOriginalFilename("test.txt");
        document.setFileSize(12L);
        document.setContentType("text/plain");
        document.setStorageKey("test");
        document.setDocumentText(DOCUMENT_TEXT);
        document.setTextLength(DOCUMENT_TEXT.length());
        documents.save(document);
        long id = document.getId();
        kbIds.add(id);
        var vector = new float[1024];
        vector[0] = 1;
        String metadata = JSON.writeValueAsString(Map.of("kb_id", Long.toString(id), "source_kb_id", Long.toString(id)));
        jdbc.update("INSERT INTO vector_store VALUES (?, ?, ?::jsonb, ?::public.vector)",
                UUID.randomUUID(), "事务笔记", metadata, Arrays.toString(vector));
        jdbc.update("UPDATE knowledge_bases SET vector_status='COMPLETED',chunk_count=1 WHERE id=?", id);
        return id;
    }

    private JsonNode api(String method, String suffix, Object body) throws Exception {
        return call(admin, method, "/api/llm-provider" + suffix, body);
    }

    private JsonNode call(AuthenticatedHttp user, String method, String path, Object body) throws Exception {
        return JSON.readTree(user.send(request(method, path, body), HttpResponse.BodyHandlers.ofString()).body());
    }

    private HttpRequest request(String method, String path, Object body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
    }

    private void assertCode(JsonNode response, int expected) {
        assertThat(response.path("code").asInt()).as(response.toString()).isEqualTo(expected);
    }
}
