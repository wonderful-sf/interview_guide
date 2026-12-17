package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import com.scnu.interview_guide.modules.interview.listener.*;
import com.scnu.interview_guide.modules.interview.service.*;
import com.scnu.interview_guide.modules.interview.dto.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 隔离 HTTP+PostgreSQL+Redis 联调，AI 为本地 ChatModel，仍运行真实 entity 转换。 */
@EnabledIfSystemProperty(named = "interview.flow.integration", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.auth.shared-workspace-enabled=true",
        "app.rate-limit.enabled=false",
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "spring.data.redis.port=${resume.test.redis-port}",
        "app.storage.access-key=test-access", "app.storage.secret-key=test-secret"})
@Import(InterviewTestAiConfig.class)
class InterviewFlowIntegrationTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired InterviewTestAiConfig.State ai;
    @Autowired EvaluateStreamConsumer consumer;
    @Autowired EvaluateStreamProducer producer;
    @Autowired InterviewEvaluationProperties properties;
    @Autowired InterviewPersistenceService persistence;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService testAccounts;
    private final AuthenticatedHttp http = new AuthenticatedHttp(() -> port, () -> testAccounts);
    private final List<String> ids = new ArrayList<>();
    private final List<Long> resumeIds = new ArrayList<>();

    @BeforeEach void setup() {
        ai.questionCalls.set(0); ai.evaluationCalls.set(0); ai.failEvaluation.set(false);
        ai.started = new CountDownLatch(0); ai.release = new CountDownLatch(0);
        properties.setEnabled(true); consumer.start();
    }
    @AfterEach void cleanup() throws Exception {
        ai.release.countDown(); consumer.stop(); properties.setEnabled(false);
        for (String id : ids) { if (persistence.find(id).isPresent()) request("DELETE", "/api/interview/sessions/" + id, null); }
        for (Long id : resumeIds) jdbc.update("DELETE FROM resumes WHERE id=?", id);
        redis.delete("interview:evaluate:tasks");
    }

    @Test void createDraftResumeSubmitAsyncReportPdfAndDelete() throws Exception {
        String requestId = UUID.randomUUID().toString();
        var session = create(requestId, null);
        String id = session.path("sessionId").asString();
        assertThat(session.path("totalQuestions").asInt()).isEqualTo(6); // 三道主问题及三道追问。
        assertThat(session.path("questions").get(1).path("isFollowUp").asBoolean()).isTrue();
        assertThat(create(requestId, null).path("sessionId").asString()).isEqualTo(id);
        assertThat(ai.questionCalls).hasValue(1);
        assertThat(request("POST", path(id, "/answers"), "{\"questionIndex\":2,\"answer\":\"跳过前面的题\"}").path("code").asInt()).isEqualTo(400);
        request("PUT", path(id, "/answers"), answer(0, "我的事务草稿"));
        redis.delete("interview:questions:" + id);
        var restored = request("GET", path(id, ""), null).path("data");
        assertThat(restored.path("currentQuestionIndex").asInt()).isZero();
        assertThat(restored.path("questions").get(0).path("userAnswer").asString()).isEqualTo("我的事务草稿");
        ai.started = new CountDownLatch(1); ai.release = new CountDownLatch(1);
        for (int i = 0; i < 6; i++) {
            var response = request("POST", path(id, "/answers"), answer(i, "事务通过原子提交和回滚保证一致性"));
            assertThat(response.path("code").asInt()).isEqualTo(200);
            assertThat(response.path("data").path("hasNextQuestion").asBoolean()).isEqualTo(i < 5);
        }
        assertThat(ai.started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(request("GET", path(id, "/details"), null).path("data").path("evaluateStatus").asString()).isEqualTo("PROCESSING");
        assertThat(request("GET", path(id, "/report"), null).path("code").asInt()).isEqualTo(3007);
        ai.release.countDown();
        var detail = await(id, "COMPLETED");
        assertThat(detail.path("status").asString()).isEqualTo("EVALUATED");
        assertThat(detail.path("answers").size()).isEqualTo(6);
        assertThat(detail.path("overallScore").asInt()).isEqualTo(75);
        int calls = ai.evaluationCalls.get();
        var report = request("GET", path(id, "/report"), null);
        assertThat(report.path("data").path("referenceAnswers").size()).isEqualTo(6);
        var pdf = http.send(HttpRequest.newBuilder(URI.create(url(path(id, "/export")))).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(pdf.headers().firstValue("content-type").orElse("")).startsWith("application/pdf");
        Path output = Path.of("target/pdf-preview/interview-report-sample.pdf"); Files.createDirectories(output.getParent()); Files.write(output, pdf.body());
        try (var document = new com.itextpdf.kernel.pdf.PdfDocument(new com.itextpdf.kernel.pdf.PdfReader(new java.io.ByteArrayInputStream(pdf.body())))) {
            assertThat(com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor.getTextFromPage(document.getPage(1))).contains("模拟面试报告", "75 / 100");
        }
        producer.sendEvaluateTask(id); Thread.sleep(150);
        assertThat(ai.evaluationCalls).hasValue(calls);
        assertThat(request("PUT", path(id, "/answers"), answer(0, "结束后改答案")).path("code").asInt()).isEqualTo(3006);
        assertThat(request("DELETE", path(id, ""), null).path("code").asInt()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM interview_answers WHERE session_id=?", Integer.class, id)).isZero();
        assertThat(request("GET", path(id, ""), null).path("code").asInt()).isEqualTo(3001);
    }

    @Test void resumeModeReusesUnfinishedSessionAndEarlySubmissionScoresUnansweredZero() throws Exception {
        Long resumeId = jdbc.queryForObject("INSERT INTO resumes(account_id,file_hash,original_filename,resume_text,uploaded_at) VALUES(?,?,?,?,CURRENT_TIMESTAMP) RETURNING id",
                Long.class, http.accountId(), UUID.randomUUID().toString(), "合成简历.txt", "Java后端项目经验");
        resumeIds.add(resumeId);
        var session = create(UUID.randomUUID().toString(), resumeId);
        String id = session.path("sessionId").asString();
        assertThat(ai.questionCalls).hasValue(2); // 简历题和方向题并行。
        assertThat(create(UUID.randomUUID().toString(), resumeId).path("sessionId").asString()).isEqualTo(id);
        assertThat(request("GET", "/api/interview/sessions/unfinished/" + resumeId, null).path("data").path("sessionId").asString()).isEqualTo(id);
        assertThat(request("GET", "/api/resumes/" + resumeId + "/detail", null).path("data").path("interviews").size()).isEqualTo(1);
        request("POST", path(id, "/answers"), answer(0, "事务原子提交"));
        request("POST", path(id, "/complete"), null); request("POST", path(id, "/complete"), null);
        var detail = await(id, "COMPLETED");
        assertThat(detail.path("overallScore").asInt()).isEqualTo(12); // 75/6向下取整。
        assertThat(detail.path("answers").get(1).path("score").asInt()).isZero();
    }

    @Test void assistantBindsConfirmedFileAndReusesTheCreatedSessionOnRetry() throws Exception {
        Long accountId = http.accountId();
        Long resumeId = jdbc.queryForObject("""
                INSERT INTO resumes (account_id, file_hash, original_filename, storage_key, resume_text, uploaded_at)
                VALUES (?, ?, '求职助手测试.pdf', 'resume/phase1', 'Java 项目经验', CURRENT_TIMESTAMP) RETURNING id
                """, Long.class, accountId, UUID.randomUUID().toString());
        resumeIds.add(resumeId);
        String previous = create(UUID.randomUUID().toString(), resumeId).path("sessionId").asString();
        resumeIds.add(jdbc.queryForObject("""
                INSERT INTO resumes (account_id, file_hash, original_filename, storage_key, resume_text, uploaded_at)
                VALUES (?, ?, '后来上传.pdf', 'resume/phase3', '另一份简历', CURRENT_TIMESTAMP) RETURNING id
                """, Long.class, accountId, UUID.randomUUID().toString()));
        String body = mapper.writeValueAsString(Map.of("accountId", accountId, "skillId", "java-backend",
                "questionCount", 3, "resumeSelection", Map.of("fileId", resumeId), "requestId", UUID.randomUUID().toString()));
        var internalRequest = HttpRequest.newBuilder(URI.create(url("/internal/v1/assistant-tools/mock-interviews")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var client = HttpClient.newHttpClient();

        var first = mapper.readTree(client.send(internalRequest, HttpResponse.BodyHandlers.ofString()).body());
        assertThat(first.path("code").asInt()).as(first.toString()).isEqualTo(200);
        var card = first.path("data");
        String newSession = card.path("sessionId").asString();
        ids.add(newSession);
        assertThat(newSession).isNotBlank().isNotEqualTo(previous);
        assertThat(card.path("resumeLabel").asString()).isEqualTo("求职助手测试.pdf");
        assertThat(persistence.require(newSession).getAccountId()).isEqualTo(accountId);
        assertThat(persistence.require(newSession).getResumeId()).isEqualTo(resumeId);
        assertThat(request("GET", path(newSession, ""), null).path("code").asInt()).isEqualTo(200);

        int calls = ai.questionCalls.get();
        var retry = mapper.readTree(client.send(internalRequest, HttpResponse.BodyHandlers.ofString()).body());
        assertThat(retry.path("data")).isEqualTo(card);
        assertThat(ai.questionCalls).hasValue(calls);
    }

    @Test void failingEvaluationRetriesFourTimesAndNeverSavesFakeReport() throws Exception {
        ai.failEvaluation.set(true);
        String id = create(UUID.randomUUID().toString(), null).path("sessionId").asString();
        request("POST", path(id, "/complete"), null);
        var detail = await(id, "FAILED");
        assertThat(ai.evaluationCalls).hasValue(4);
        assertThat(detail.path("evaluateError").asString()).doesNotContain("private");
        assertThat(persistence.require(id).getReportJson()).isNull();
    }

    @Test void staleAttemptCannotWriteOrRenewAndReportFailureRollsBackState() throws Exception {
        consumer.stop();
        String id = create(UUID.randomUUID().toString(), null).path("sessionId").asString();
        persistence.complete(id);
        assertThat(persistence.claim(id, "old")).isTrue();
        jdbc.update("UPDATE interview_sessions SET evaluate_updated_at=? WHERE session_id=?", LocalDateTime.now().minusMinutes(6), id);
        assertThat(persistence.recover(LocalDateTime.now().minusMinutes(5), LocalDateTime.now().minusMinutes(5), 3)).contains(id);
        assertThat(persistence.claim(id, "new")).isTrue();
        assertThat(persistence.renew(id, "old")).isFalse();
        var broken = new InterviewReportDTO(id, 6, 50, List.of(), List.of(new InterviewReportDTO.QuestionEvaluation(0, "题目", "分类", "答案", 50, "反馈")),
                "报告", List.of(), List.of(), null);
        assertThat(persistence.saveReport(id, "old", broken)).isFalse();
        assertThatThrownBy(() -> persistence.saveReport(id, "new", broken)).isInstanceOf(RuntimeException.class);
        assertThat(persistence.require(id).getEvaluateStatus()).isEqualTo("PROCESSING");
        assertThat(persistence.require(id).getReportJson()).isNull();
    }

    @Test void concurrentDuplicateAnswersDoNotAdvanceTwiceAndJdSkillsAreAvailable() throws Exception {
        String id = create(UUID.randomUUID().toString(), null).path("sessionId").asString();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> request("POST", path(id, "/answers"), answer(0, "并发提交A")));
            var b = executor.submit(() -> request("POST", path(id, "/answers"), answer(0, "并发提交B")));
            assertThat(a.get().path("code").asInt()).isEqualTo(200); assertThat(b.get().path("code").asInt()).isEqualTo(200);
        }
        assertThat(persistence.require(id).getCurrentQuestionIndex()).isEqualTo(1);
        assertThat(persistence.findAnswers(id)).hasSize(1);
        assertThat(request("GET", "/api/interview/skills", null).path("data").size()).isEqualTo(10);
        String jd = "要求熟悉Java、Spring Boot、MySQL数据库事务、索引优化、Redis缓存设计，具有后端项目经验，能够分析高并发问题。";
        var parsed = request("POST", "/api/interview/skills/parse-jd", mapper.writeValueAsString(Map.of("jdText", jd)));
        assertThat(parsed.path("code").asInt()).isEqualTo(200);
        assertThat(parsed.path("data").get(0).path("key").asString()).isEqualTo("MYSQL");
        assertThat(request("POST", "/api/interview/sessions", "{\"skillId\":\"java-backend\",\"questionCount\":99}").path("code").asInt()).isEqualTo(400);
    }

    private JsonNode create(String requestId, Long resumeId) throws Exception {
        var body = new HashMap<String,Object>(); body.put("skillId", "java-backend"); body.put("questionCount", 3); body.put("requestId", requestId);
        if (resumeId != null) body.put("resumeId", resumeId);
        var response = request("POST", "/api/interview/sessions", mapper.writeValueAsString(body));
        assertThat(response.path("code").asInt()).as(response.toString()).isEqualTo(200);
        String id = response.path("data").path("sessionId").asString(); if (!ids.contains(id)) ids.add(id);
        return response.path("data");
    }
    private JsonNode await(String id, String status) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        JsonNode detail;
        do {
            detail = request("GET", path(id, "/details"), null).path("data");
            if (status.equals(detail.path("evaluateStatus").asString())) return detail;
            Thread.sleep(40);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("等待评估状态失败: " + detail);
    }
    private String path(String id, String suffix) { return "/api/interview/sessions/" + id + suffix; }
    private String url(String path) { return "http://127.0.0.1:" + port + path; }
    private String answer(int index, String answer) throws Exception { return mapper.writeValueAsString(Map.of("questionIndex", index, "answer", answer)); }
    private JsonNode request(String method, String path, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(url(path))).header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return mapper.readTree(http.send(builder.build(), HttpResponse.BodyHandlers.ofString()).body());
    }
}
