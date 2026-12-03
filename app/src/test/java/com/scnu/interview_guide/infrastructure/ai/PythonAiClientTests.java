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
    private HttpServer server;
    private PythonAiClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var properties = new PythonAiProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        client = new PythonAiClient(properties);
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
        assertThat(recordedBody.get().path("resumeText").asText()).isEqualTo("合成正文");
        assertThat(recordedBody.get().path("attemptId").asText()).isEqualTo("test-attempt");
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

    private void reply(HttpExchange exchange, int status, String content) throws IOException {
        try (exchange) {
            byte[] requestBody = exchange.getRequestBody().readAllBytes();
            recordedBody.set(requestBody.length == 0 ? null : json.readTree(requestBody));
            recordedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            recordedRequestId.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (!exchange.getResponseHeaders().containsKey("Content-Type")) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
            }
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
