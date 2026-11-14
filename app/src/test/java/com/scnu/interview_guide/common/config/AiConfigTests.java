package com.scnu.interview_guide.common.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiConfigTests {

    @Test
    @DisplayName("AI 完整请求超时生效，不被较长读取超时或内部重试延长")
    void requestDeadlineStopsSlowResponse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            new ApplicationContextRunner()
                    .withUserConfiguration(TestConfig.class, AiConfig.class)
                    .withPropertyValues(
                            "app.ai.base-url=http://127.0.0.1:" + server.getAddress().getPort(),
                            "app.ai.api-key=test-ai-key", "app.ai.model=test-model",
                            "app.ai.request-timeout=200ms", "app.ai.read-timeout=5s")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        AiConfigProperties settings = context.getBean(AiConfigProperties.class);
                        assertThat(settings.getConnectTimeout()).isEqualTo(Duration.ofSeconds(10));
                        assertThat(settings.getWriteTimeout()).isEqualTo(Duration.ofSeconds(30));
                        assertThat(settings.getMaxRetries()).isZero();
                        long started = System.nanoTime();
                        assertThatThrownBy(() -> context.getBean(ChatClient.class).prompt().user("timeout test").call().content())
                                .isInstanceOf(RuntimeException.class);
                        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
                    });
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("实际 HTTP 请求保留专属路径及单个 v1，携带凭据和模型，并能解析回复")
    void sendRequestToConfiguredBaseUrl() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicBoolean authenticated = new AtomicBoolean();
        server.createContext("/", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authenticated.set("Bearer test-ai-key".equals(exchange.getRequestHeaders().getFirst("Authorization")));
            byte[] response = """
                    {"id":"test-chat","object":"chat.completion","created":1,"model":"test-model",
                     "choices":[{"index":0,"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) {
                output.write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            new ApplicationContextRunner()
                    .withUserConfiguration(TestConfig.class, AiConfig.class)
                    .withPropertyValues(
                            "app.ai.base-url=http://127.0.0.1:" + server.getAddress().getPort() + "/compatible-mode/v1",
                            "app.ai.api-key=test-ai-key",
                            "app.ai.model=test-model",
                            "app.ai.connect-timeout=2s",
                            "app.ai.read-timeout=5s",
                            "app.ai.max-retries=0")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        String reply = context.getBean(ChatClient.class).prompt().user("测试连通性").call().content();
                        assertThat(reply).isEqualTo("OK");
                        assertThat(requestPath.get()).isEqualTo("/compatible-mode/v1/chat/completions");
                        assertThat(authenticated.get()).isTrue();
                        assertThat(requestBody.get()).containsPattern("\"model\"\\s*:\\s*\"test-model\"");
                        assertThat(requestBody.get()).contains("测试连通性");
                    });
        } finally {
            server.stop(0);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiConfigProperties.class)
    static class TestConfig {
    }
}
