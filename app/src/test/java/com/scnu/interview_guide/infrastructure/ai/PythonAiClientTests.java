package com.scnu.interview_guide.infrastructure.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        properties.setServiceToken("test-service-token");
        client = new PythonAiClient(properties);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void postsAuthorizedScoringRequestAndReadsSharedSample() throws IOException {
        String sample = Files.readString(Path.of("..", "contracts", "ai", "examples", "resume-analysis-response.json"));
        server.createContext("/internal/v1/ai/resume-analysis", exchange -> reply(exchange, 200, sample));
        var result = client.analyzeResume("合成正文", "test-attempt",
                new ChatModelConnection("https://models.example.com/v1", "example-chat", "test-key", 0.2));

        assertThat(recordedAuthorization.get()).isEqualTo("Bearer test-service-token");
        assertThat(recordedRequestId.get()).isNotBlank();
        assertThat(recordedBody.get().path("resumeText").asText()).isEqualTo("合成正文");
        assertThat(recordedBody.get().path("attemptId").asText()).isEqualTo("test-attempt");
        assertThat(recordedBody.get().path("timeoutMs").asLong()).isEqualTo(180_000);
        assertThat(recordedBody.get().path("modelConfig").path("apiKey").asText()).isEqualTo("test-key");
        assertThat(result.overallScore()).isEqualTo(72);
        assertThat(result.scoreDetail().projectScore()).isEqualTo(24);
    }

    @Test
    void rejectsFailureWithoutPropagatingUpstreamBody() {
        server.createContext("/internal/v1/providers/chat/test",
                exchange -> reply(exchange, 401, "{\"detail\":\"private upstream body\"}"));

        assertThatThrownBy(() -> client.testChatModel(
                new ChatModelConnection("https://models.example.com/v1", "example-chat", "test-key", 0.2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Python AI 返回错误")
                .hasNoCause();
    }

    private void reply(HttpExchange exchange, int status, String content) throws IOException {
        try (exchange) {
            recordedBody.set(json.readTree(exchange.getRequestBody()));
            recordedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            recordedRequestId.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
