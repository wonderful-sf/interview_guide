package com.scnu.interview_guide.infrastructure.ai;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.scnu.interview_guide.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PythonAiClientTests {
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<JsonNode> recordedBody = new AtomicReference<>();
    private final AtomicReference<String> recordedAuthorization = new AtomicReference<>();
    private final AtomicReference<String> recordedRequestId = new AtomicReference<>();
    private final AtomicReference<String> recordedInternalToken = new AtomicReference<>();
    private final AtomicReference<String> recordedPath = new AtomicReference<>();
    private HttpServer server;
    private PythonAiClient client;
    private AiServiceProperties service;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var properties = new PythonAiProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        service = new AiServiceProperties();
        client = new PythonAiClient(properties, service);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void postsScoringRequestWithoutAuthorizationAndReadsSharedSample() throws IOException {
        String sample = Files.readString(Path.of("..", "contracts", "ai", "examples", "resume-analysis-response.json"));
        server.createContext("/internal/v1/ai/resume-analysis", exchange -> reply(exchange, 200, sample));
        var result = client.analyzeResume("合成正文", "test-attempt");

        assertThat(recordedAuthorization.get()).isNull();
        assertThat(recordedRequestId.get()).isNotBlank();
        assertThat(recordedBody.get().path("resumeText").asString()).isEqualTo("合成正文");
        assertThat(recordedBody.get().path("attemptId").asString()).isEqualTo("test-attempt");
        assertThat(recordedBody.get().path("timeoutMs").asLong()).isEqualTo(180_000);
        assertThat(recordedBody.get().has("modelConfig")).isFalse();
        assertThat(result.overallScore()).isEqualTo(72);
        assertThat(result.scoreDetail().projectScore()).isEqualTo(24);
    }

    @Test
    void readsEmbeddingAvailabilityWithoutAuthorization() {
        server.createContext("/internal/v1/providers/embedding/availability",
                exchange -> reply(exchange, 200, "{\"available\":true}"));

        assertThat(client.embeddingConfigured()).isTrue();
        assertThat(recordedAuthorization.get()).isNull();
        assertThat(recordedRequestId.get()).isNotBlank();
    }

    @Test
    void genericInternalRequestUsesTheConfiguredInternalTokenAndRejectsNonInternalPaths() {
        service.setInternalToken("local-test-token");
        server.createContext("/internal/v1/ai/interviewer/sessions",
                exchange -> reply(exchange, 200, "{\"sessionId\":\"adaptive-1\"}"));

        JsonNode response = client.internalRequest(org.springframework.http.HttpMethod.POST,
                "/internal/v1/ai/interviewer/sessions", Map.of("mode", "ADAPTIVE"), JsonNode.class);

        assertThat(response.path("sessionId").asString()).isEqualTo("adaptive-1");
        assertThat(recordedBody.get().path("mode").asString()).isEqualTo("ADAPTIVE");
        assertThat(recordedInternalToken.get()).isEqualTo("local-test-token");
        assertThat(recordedRequestId.get()).isNotBlank();
        assertThatThrownBy(() -> client.internalRequest(org.springframework.http.HttpMethod.GET,
                "/api/private", null, JsonNode.class)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void genericInternalStreamPreservesEventNamesAndJsonData() {
        service.setInternalToken("local-test-token");
        server.createContext("/internal/v1/ai/interviewer/submit-stream", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "event: stage\ndata: {\"stage\":\"EVALUATE\"}\n\n"
                    + "event: chunk\ndata: {\"text\":\"追问\"}\n\n"
                    + "event: done\ndata: {\"sessionId\":\"adaptive-1\"}\n\n");
        });

        var frames = client.internalStream("/internal/v1/ai/interviewer/submit-stream",
                Map.of("sessionId", "adaptive-1", "answer", "合成回答"))
                .collectList().block(Duration.ofSeconds(5));

        assertThat(frames).extracting(frame -> frame.event()).containsExactly("stage", "chunk", "done");
        assertThat(frames.get(1).data().path("text").asString()).isEqualTo("追问");
        assertThat(recordedBody.get().path("answer").asString()).isEqualTo("合成回答");
        assertThat(recordedInternalToken.get()).isEqualTo("local-test-token");
        assertThat(recordedRequestId.get()).isNotBlank();
    }

    @Test
    void streamsKnowledgeAnswerWithoutAuthorization() {
        server.createContext("/internal/v1/ai/knowledge-answer-stream", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "data: {\"event\":\"chunk\",\"text\":\"回答\"}\n\n"
                    + "data: {\"event\":\"done\"}\n\n");
        });

        var chunks = client.streamKnowledgeAnswer(Map.of("question", "测试问题"))
                .collectList().block(Duration.ofSeconds(5));

        assertThat(chunks).containsExactly("回答");
        assertThat(recordedAuthorization.get()).isNull();
        assertThat(recordedRequestId.get()).isNotBlank();
    }

    @Test
    void usesNamedAssistantFramesAndTheDistinctSendAndResumeRequestShapes() {
        String base = "/internal/v1/ai/assistant";
        server.createContext(base + "/candidate/stream", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "event: stage\ndata: {\"stage\":\"ROUTING\"}\n\n"
                    + "event: chunk\ndata: {\"text\":\"回答\"}\n\n"
                    + "event: interrupt\ndata: {\"actionType\":\"MOCK_INTERVIEW\"}\n\n");
        });
        server.createContext(base + "/candidate/resume", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "event: done\ndata: {\"answer\":\"完成\"}\n\n");
        });
        var frames = client.streamCandidateAssistant("assistant-session-7", 10L, "模拟面试", List.of())
                .collectList().block(Duration.ofSeconds(5));
        assertThat(frames).extracting(frame -> frame.event()).containsExactly("stage", "chunk", "interrupt");
        assertThat(frames.get(1).data().path("text").asString()).isEqualTo("回答");
        assertThat(recordedBody.get().path("input").path("threadId").asString()).isEqualTo("assistant-session-7");
        assertThat(recordedBody.get().path("timeoutMs").asInt()).isPositive();

        var done = client.resumeCandidateAssistant("assistant-session-7", 10L, "confirm", "senior", 8)
                .blockLast(Duration.ofSeconds(5));
        assertThat(done.event()).isEqualTo("done");
        assertThat(recordedBody.get().has("input")).isFalse();
        assertThat(recordedBody.get().path("decision").asString()).isEqualTo("confirm");
        assertThat(recordedBody.get().path("questionCount").asInt()).isEqualTo(8);
    }

    @Test
    void streamsHrAssistantAndResumesWithoutCandidateOnlyFields() {
        String base = "/internal/v1/ai/assistant";
        server.createContext(base + "/hr/stream", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "event: interrupt\ndata: {\"actionType\":\"START_CONVERSATION\"}\n\n");
        });
        server.createContext(base + "/hr/resume", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "event: done\ndata: {\"answer\":\"已发起\"}\n\n");
        });

        var frames = client.streamHrAssistant("assistant-session-9", 5L, "联系第一个候选人", List.of())
                .collectList().block(Duration.ofSeconds(5));
        assertThat(frames).extracting(frame -> frame.event()).containsExactly("interrupt");
        assertThat(recordedBody.get().path("input").path("accountId").asLong()).isEqualTo(5L);

        var done = client.resumeHrAssistant("assistant-session-9", 5L, "confirm", 21L, "改过的招呼语")
                .blockLast(Duration.ofSeconds(5));
        assertThat(done.event()).isEqualTo("done");
        assertThat(recordedBody.get().path("jobId").asLong()).isEqualTo(21L);
        assertThat(recordedBody.get().path("greeting").asString()).isEqualTo("改过的招呼语");
        // Python 的 HrResumeInput 禁止额外字段，不能带上求职助手专用参数。
        assertThat(recordedBody.get().has("difficulty")).isFalse();
        assertThat(recordedBody.get().has("questionCount")).isFalse();
    }

    @Test
    void sendsNumericKnowledgeBaseIdsForVectorSearch() {
        server.createContext("/internal/v1/ai/knowledge-vector-search",
                exchange -> reply(exchange, 200, "{\"chunks\":[]}"));

        assertThat(client.searchKnowledgeVectors("事务", List.of(1L, 2L), 3, 0.28)).isEmpty();
        JsonNode kbIds = recordedBody.get().path("kbIds");
        assertThat(kbIds.isArray()).isTrue();
        assertThat(kbIds.size()).isEqualTo(2);
        assertThat(kbIds.get(0).isIntegralNumber()).isTrue();
        assertThat(kbIds.get(0).asLong()).isEqualTo(1L);
        assertThat(kbIds.get(1).isIntegralNumber()).isTrue();
        assertThat(kbIds.get(1).asLong()).isEqualTo(2L);
    }

    @Test
    void rejectsFailureWithoutPropagatingUpstreamBody() {
        server.createContext("/internal/v1/providers/chat/test-id/test",
                exchange -> reply(exchange, 503, "{\"detail\":\"private upstream body\"}"));

        assertThatThrownBy(() -> client.probeProvider("/chat/test-id/test", Object.class))
                .isInstanceOf(BusinessException.class)
                .hasMessageNotContaining("private upstream body")
                .hasNoCause();
    }

    @Test
    void logsBoundedStreamingErrorBodyAndPreservesCause() {
        server.createContext("/internal/v1/ai/knowledge-answer-stream", exchange ->
                reply(exchange, 503, "upstream diagnostic, api_key=test-value " + "x".repeat(5000) + "discarded-tail"));
        Logger logger = (Logger) LoggerFactory.getLogger(PythonAiClient.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatThrownBy(() -> client.streamKnowledgeAnswer(Map.of("question", "测试问题"))
                    .blockLast(Duration.ofSeconds(5)))
                    .hasMessage("请求 Python AI 回答失败")
                    .hasRootCauseMessage("Python AI 返回 HTTP 503");
            assertThat(appender.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("status=503", "upstream diagnostic, api_key=[redacted]")
                    .doesNotContain("test-value", "discarded-tail"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void omitsInternalTokenHeaderWhenNoTokenIsConfigured() {
        server.createContext("/internal/v1/ai/knowledge-vector-search",
                exchange -> reply(exchange, 200, "{\"chunks\":[]}"));

        client.searchKnowledgeVectors("事务", List.of(1L), 3, 0.28);

        assertThat(recordedInternalToken.get()).isNull();
    }

    @Test
    void sendsConfiguredInternalTokenOnJsonAndStreamingCalls() {
        service.setInternalToken("local-test-token");
        server.createContext("/internal/v1/ai/knowledge-vector-search",
                exchange -> reply(exchange, 200, "{\"chunks\":[]}"));
        server.createContext("/internal/v1/ai/assistant/candidate/stream", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            reply(exchange, 200, "event: done\ndata: {\"answer\":\"完成\"}\n\n");
        });

        client.searchKnowledgeVectors("事务", List.of(1L), 3, 0.28);
        assertThat(recordedInternalToken.get()).isEqualTo("local-test-token");

        client.streamCandidateAssistant("assistant-session-11", 10L, "你好", List.of())
                .blockLast(Duration.ofSeconds(5));
        assertThat(recordedInternalToken.get()).isEqualTo("local-test-token");
    }

    private void reply(HttpExchange exchange, int status, String content) throws IOException {
        try (exchange) {
            byte[] requestBody = exchange.getRequestBody().readAllBytes();
            recordedBody.set(requestBody.length == 0 ? null : json.readTree(requestBody));
            recordedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            recordedRequestId.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            recordedPath.set(exchange.getRequestURI().getPath());
            recordedInternalToken.set(exchange.getRequestHeaders().getFirst(PythonAiClient.INTERNAL_TOKEN_HEADER));
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (!exchange.getResponseHeaders().containsKey("Content-Type")) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
            }
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
