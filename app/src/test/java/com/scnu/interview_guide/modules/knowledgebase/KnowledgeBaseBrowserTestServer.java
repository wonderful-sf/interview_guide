package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.InterviewGuideApplication;
import org.springframework.boot.SpringApplication;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** 浏览器验收专用入口；可显式启动本地 Embedding HTTP 替身，不调用真实模型。 */
public class KnowledgeBaseBrowserTestServer {
    public static void main(String[] args) throws Exception {
        List<String> options = new ArrayList<>(Arrays.asList(args));
        HttpServer stub = null;
        if (Boolean.getBoolean("knowledgebase.browser.async")) {
            stub = startEmbeddingStub();
            options.addAll(List.of("--app.embedding.enabled=true", "--app.embedding.api-key=test-embedding-key",
                    "--app.embedding.model=test-embedding", "--app.embedding.dimensions=1024",
                    "--app.embedding.base-url=http://127.0.0.1:18091/v1",
                    "--app.knowledge-base.vectorization.enabled=true"));
        }
        try {
            SpringApplication.run(InterviewGuideApplication.class, options.toArray(String[]::new));
        } catch (RuntimeException error) {
            if (stub != null) stub.stop(0);
            throw error;
        }
    }

    /** 仅测试入口使用：一次调用等待一秒，让浏览器能观察到处理中状态。 */
    private static HttpServer startEmbeddingStub() throws Exception {
        var json = new ObjectMapper();
        var allowFailureCase = new AtomicBoolean(false);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 18091), 0);
        server.createContext("/test/succeed", exchange -> {
            allowFailureCase.set(true);
            exchange.sendResponseHeaders(200, -1); exchange.close();
        });
        server.createContext("/v1/embeddings", exchange -> {
            var request = json.readTree(exchange.getRequestBody().readAllBytes());
            int code = 200;
            byte[] response;
            try {
                Thread.sleep(1000);
                if (request.path("input").toString().contains("kb-browser-failure") && !allowFailureCase.get()) {
                    throw new IllegalStateException("injected failure");
                }
                List<Map<String, Object>> data = new ArrayList<>();
                for (int i = 0; i < request.path("input").size(); i++) {
                    float[] vector = new float[1024]; vector[0] = 1;
                    data.add(Map.of("object", "embedding", "index", i, "embedding", vector));
                }
                response = json.writeValueAsBytes(Map.of("object", "list", "model", "test-embedding", "data", data,
                        "usage", Map.of("prompt_tokens", 1, "total_tokens", 1)));
            } catch (Exception error) {
                code = 500;
                response = "{\"error\":{\"message\":\"injected test failure\"}}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
            finally { exchange.close(); }
        });
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
        return server;
    }
}
