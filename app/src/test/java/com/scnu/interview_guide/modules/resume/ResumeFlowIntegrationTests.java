package com.scnu.interview_guide.modules.resume;

import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.support.AuthenticatedHttp;
import com.scnu.interview_guide.common.constant.AsyncTaskStreamConstants;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.service.ResumeGradingService;
import com.scnu.interview_guide.modules.resume.listener.AnalyzeStreamConsumer;
import com.scnu.interview_guide.modules.resume.service.ResumeAnalysisProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.io.ByteArrayInputStream;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 真实 HTTP、PostgreSQL、Redis 联调；模型与文件存储用可控替身，不发送真实简历。 */
@EnabledIfSystemProperty(named = "resume.flow.integration", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.auth.shared-workspace-enabled=true",
        "app.rate-limit.enabled=false",
        "spring.data.redis.port=${resume.test.redis-port}", "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.ai.api-key=test-ai-key", "app.ai.model=test-model",
        "app.storage.access-key=test-access", "app.storage.secret-key=test-secret"})
class ResumeFlowIntegrationTests {
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired AnalyzeStreamConsumer consumer;
    @Autowired ResumeAnalysisProperties properties;
    @Autowired StringRedisTemplate redis;
    @MockitoBean ResumeGradingService grading;
    @MockitoBean FileStorageService storage;
    @Autowired AccountService testAccounts;
    private final AuthenticatedHttp http = new AuthenticatedHttp(() -> port, () -> testAccounts);
    private final List<Long> createdIds = new ArrayList<>();

    @BeforeEach
    void setup() {
        reset(grading, storage);
        when(storage.uploadResume(any())).thenAnswer(call -> "test/" + UUID.randomUUID());
        when(storage.getFileUrl(anyString())).thenReturn("https://example.com/test-resume");
        when(grading.analyzeResume(anyString(), anyString())).thenReturn(analysis());
        properties.setEnabled(true);
        consumer.start();
    }

    @AfterEach
    void cleanup() throws Exception {
        consumer.stop();
        for (Long id : createdIds) {
            assertThat(request("DELETE", "/api/resumes/" + id).path("code").asInt()).isEqualTo(200);
        }
    }

    @Test
    void uploadDuplicateDetailAndDeleteUseRealQueueAndDatabase() throws Exception {
        String content = "Synthetic Java resume " + UUID.randomUUID();
        JsonNode uploaded = upload(content);
        assertThat(uploaded.path("code").asInt()).isEqualTo(200);
        JsonNode data = uploaded.path("data");
        long id = data.path("resume").path("id").asLong();
        createdIds.add(id);
        assertThat(data.path("enqueueAccepted").asBoolean()).isTrue();
        JsonNode detail = awaitStatus(id, "COMPLETED");
        assertThat(detail.path("analyses").size()).isEqualTo(1);
        assertThat(detail.path("analyses").get(0).path("overallScore").asInt()).isEqualTo(60);
        JsonNode duplicate = upload(content).path("data");
        assertThat(duplicate.path("duplicate").asBoolean()).isTrue();
        assertThat(duplicate.path("resume").path("analyzeStatus").asText()).isEqualTo("COMPLETED");
        verify(storage, times(1)).uploadResume(any());
        verify(grading, times(1)).analyzeResume(anyString(), anyString());
        var exported = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/api/resumes/" + id + "/export")).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(exported.statusCode()).isEqualTo(200);
        assertThat(exported.headers().firstValue("content-type").orElse("")).startsWith("application/pdf");
        assertThat(exported.headers().firstValue("content-disposition").orElse(""))
                .contains("attachment", "filename*=UTF-8''");
        try (PdfDocument pdf = new PdfDocument(new PdfReader(new ByteArrayInputStream(exported.body())))) {
            assertThat(PdfTextExtractor.getTextFromPage(pdf.getPage(1))).contains("简历分析报告", "60 / 100");
        }
        verify(grading, times(1)).analyzeResume(anyString(), anyString()); // 导出不触发新分析。
        awaitAcknowledged();
    }

    @Test
    void failedAnalysisCanBeRetriedFromExistingFrontendEndpoint() throws Exception {
        when(grading.analyzeResume(anyString(), anyString())).thenThrow(new IllegalStateException("synthetic failure"));
        JsonNode data = upload("Synthetic retry resume " + UUID.randomUUID()).path("data");
        long id = data.path("resume").path("id").asLong();
        createdIds.add(id);
        JsonNode failed = awaitStatus(id, "FAILED");
        assertThat(failed.path("analyses").size()).isZero();
        assertThat(failed.path("analyzeError").asText()).doesNotContain("synthetic failure");
        verify(grading, times(4)).analyzeResume(anyString(), anyString());
        doReturn(analysis()).when(grading).analyzeResume(anyString(), anyString());
        assertThat(request("POST", "/api/resumes/" + id + "/reanalyze").path("code").asInt()).isEqualTo(200);
        assertThat(awaitStatus(id, "COMPLETED").path("analyses").size()).isEqualTo(1);
        awaitAcknowledged();
    }

    @Test
    void uploadReturnsWhileAnalysisIsBlockedAndExportWithoutReportIsRejected() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(grading.analyzeResume(anyString(), anyString())).thenAnswer(call -> {
            started.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test wait expired");
            return analysis();
        });
        try {
            JsonNode data = upload("Synthetic blocked resume " + UUID.randomUUID()).path("data");
            long id = data.path("resume").path("id").asLong();
            createdIds.add(id);
            assertThat(data.path("enqueueAccepted").asBoolean()).isTrue();
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(awaitStatus(id, "PROCESSING").path("analyses").size()).isZero();
            assertThat(request("GET", "/api/resumes/" + id + "/export").path("code").asInt()).isEqualTo(2008);
        } finally {
            release.countDown();
        }
        assertThat(awaitStatus(createdIds.getLast(), "COMPLETED").path("analyses").size()).isEqualTo(1);
        assertThat(request("GET", "/api/resumes/9223372036854775807/export").path("code").asInt()).isEqualTo(2001);
        awaitAcknowledged();
    }

    private JsonNode upload(String text) throws Exception {
        String boundary = "test-" + UUID.randomUUID();
        String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"test.txt\""
                + "\r\nContent-Type: text/plain\r\n\r\n" + text + "\r\n--" + boundary + "--\r\n";
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/resumes/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body)).timeout(Duration.ofSeconds(15)).build();
        return mapper.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
    }

    private JsonNode request(String method, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(15)).build();
        return mapper.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
    }

    private JsonNode awaitStatus(long id, String status) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        JsonNode detail;
        do {
            detail = request("GET", "/api/resumes/" + id + "/detail").path("data");
            if (status.equals(detail.path("analyzeStatus").asText())) return detail;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        assertThat(detail.path("analyzeStatus").asText()).isEqualTo(status);
        return detail;
    }

    private void awaitAcknowledged() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (redis.opsForStream().size(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY) != 0 && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(redis.opsForStream().pending(AsyncTaskStreamConstants.RESUME_ANALYZE_STREAM_KEY,
                AsyncTaskStreamConstants.RESUME_ANALYZE_GROUP_NAME).getTotalPendingMessages()).isZero();
    }

    private ResumeAnalysisResponse analysis() {
        return new ResumeAnalysisResponse(60, new ResumeAnalysisResponse.ScoreDetail(10, 10, 10, 10, 20),
                "合成测试结果", List.of("基础完整"), List.of(), "合成正文");
    }
}
