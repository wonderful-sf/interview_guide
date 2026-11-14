package com.scnu.interview_guide.common.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class EmbeddingConfigTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(EmbeddingConfig.class);

    @Test
    void disabledEmbeddingDoesNotRequireCredentials() {
        runner.withPropertyValues("app.embedding.enabled=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(EmbeddingModel.class);
            assertThat(context).doesNotHaveBean("embeddingOpenAiClient");
        });
    }

    @Test
    void enabledEmbeddingRequiresCredentials() {
        runner.withPropertyValues("app.embedding.enabled=true",
                "app.embedding.base-url=http://localhost/v1", "app.embedding.model=test-embedding")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void enabledEmbeddingRejectsNonPositiveDimensions() {
        runner.withPropertyValues("app.embedding.enabled=true", "app.embedding.dimensions=0",
                "app.embedding.base-url=http://localhost/v1", "app.embedding.api-key=test-key",
                "app.embedding.model=test-embedding")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void batchEmbeddingUsesItsOwnCredentialsAndPreservesChatClient() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<CapturedRequest> requests = new CopyOnWriteArrayList<>();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(new CapturedRequest(path,
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            String body = path.endsWith("/embeddings") ? """
                    {"object":"list","model":"test-embedding",
                     "data":[{"object":"embedding","index":0,"embedding":[0.1,0.2,0.3]},
                             {"object":"embedding","index":1,"embedding":[0.4,0.5,0.6]}],
                     "usage":{"prompt_tokens":4,"total_tokens":4}}
                    """ : """
                    {"id":"chat-test","object":"chat.completion","created":1,"model":"test-chat",
                     "choices":[{"index":0,"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
                    """;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            runner.withUserConfiguration(ChatProperties.class, AiConfig.class)
                    .withPropertyValues("app.embedding.enabled=true",
                            "app.embedding.base-url=" + base + "/embedding-service/compatible-mode/v1",
                            "app.embedding.api-key=test-embedding-key", "app.embedding.model=test-embedding",
                            "app.embedding.dimensions=3",
                            "app.ai.base-url=" + base + "/chat-service/v1",
                            "app.ai.api-key=test-chat-key", "app.ai.model=test-chat")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var vectors = context.getBean(EmbeddingModel.class).embed(List.of("Java事务", "Redis缓存"));
                        assertThat(vectors).hasSize(2);
                        assertThat(vectors.getFirst()).containsExactly(0.1f, 0.2f, 0.3f);
                        assertThat(vectors.getLast()).containsExactly(0.4f, 0.5f, 0.6f);
                        assertThat(context.getBean(ChatClient.class).prompt().user("hello").call().content()).isEqualTo("OK");
                        assertThat(requests).hasSize(2);
                        CapturedRequest embedding = requests.getFirst();
                        assertThat(embedding.path()).isEqualTo("/embedding-service/compatible-mode/v1/embeddings");
                        assertThat(embedding.authorization()).isEqualTo("Bearer test-embedding-key");
                        var json = new ObjectMapper().readTree(embedding.body());
                        assertThat(json.path("model").asText()).isEqualTo("test-embedding");
                        assertThat(json.path("dimensions").asInt()).isEqualTo(3);
                        assertThat(json.path("encoding_format").asText()).isEqualTo("float");
                        assertThat(json.path("input").size()).isEqualTo(2);
                        assertThat(json.path("input").get(0).asText()).isEqualTo("Java事务");
                        assertThat(json.path("input").get(1).asText()).isEqualTo("Redis缓存");
                        assertThat(requests.getLast().path()).isEqualTo("/chat-service/v1/chat/completions");
                        assertThat(requests.getLast().authorization()).isEqualTo("Bearer test-chat-key");
                    });
        } finally {
            server.stop(0);
        }
    }

    private record CapturedRequest(String path, String authorization, String body) { }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiConfigProperties.class)
    static class ChatProperties { }
}
