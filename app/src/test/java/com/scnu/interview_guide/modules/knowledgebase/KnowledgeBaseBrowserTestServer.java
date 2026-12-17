package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.InterviewGuideApplication;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.CreateRequest;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.DefaultProvider;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.EmbeddingRequest;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import org.springframework.context.ConfigurableApplicationContext;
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
            options.addAll(List.of("--app.ai.providers-enabled=true",
                    "--app.knowledge-base.vectorization.enabled=true"));
        }
        try {
            var context = SpringApplication.run(InterviewGuideApplication.class, options.toArray(String[]::new));
            // 新隔离MinIO没有任何桶，浏览器测试须显式准备自己的桶。
            if (Boolean.getBoolean("knowledgebase.browser.async")) {
                configureModels(context);
                var client = context.getBean(software.amazon.awssdk.services.s3.S3Client.class);
                String bucket = context.getBean(com.scnu.interview_guide.common.config.StorageConfigProperties.class).getBucket();
                try { client.headBucket(software.amazon.awssdk.services.s3.model.HeadBucketRequest.builder().bucket(bucket).build()); }
                catch (software.amazon.awssdk.services.s3.model.NoSuchBucketException missing) {
                    client.createBucket(software.amazon.awssdk.services.s3.model.CreateBucketRequest.builder().bucket(bucket).build());
                }
            }
        } catch (RuntimeException error) {
            if (stub != null) stub.stop(0);
            throw error;
        }
    }

    /** 将浏览器替身注册到隔离 Python 服务，用同一连接完成文字及向量调用。 */
    public static void configureModels(ConfigurableApplicationContext context) {
        String db = context.getEnvironment().getRequiredProperty("spring.datasource.url");
        if (!db.contains(":55439/")) {
            context.close();
            throw new IllegalArgumentException("Browser AI fixtures require an isolated PostgreSQL database");
        }
        var providers = context.getBean(LlmProviderConfigService.class);
        String id = "browser-test-chat";
        String modelUrl = "http://127.0.0.1:18091/v1";
        if (providers.listProviders().stream().noneMatch(model -> model.id().equals(id))) {
            providers.createProvider(new CreateRequest(id, modelUrl, "test-chat-key", "test-chat", 0.2));
        }
        providers.updateDefaultProvider(new DefaultProvider(id));
        providers.saveEmbedding(new EmbeddingRequest(modelUrl, "test-embedding-key", "test-embedding"));
    }

    /** 仅测试入口使用：一次调用等待一秒，让浏览器能观察到处理中状态。 */
    public static HttpServer startEmbeddingStub() throws Exception {
        var json = new ObjectMapper();
        var allowFailureCase = new AtomicBoolean(false);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 18091), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/chat/completions", exchange -> {
            var request = json.readTree(exchange.getRequestBody().readAllBytes());
            if (!request.path("stream").asBoolean()) {
                var items = new ArrayList<Map<String,Object>>();
                for (int i=1;i<=5;i++) items.add(Map.of("category","核心概念","question","知识库生成题目"+i,
                        "referenceAnswer","浏览器本地参考答案", "keyPoints",List.of("评分要点"),"scoringRubric","回答要点得分",
                        "followUps",List.of(Map.of("question","深入追问","referenceAnswer","追问答案","keyPoints",List.of("追问要点"),"scoringRubric","追问评分"))));
                String content=request.path("messages").toString().contains("你是知识库检索查询改写助手")
                        ? "事务" : json.writeValueAsString(Map.of("questions",items));
                byte[] body=json.writeValueAsBytes(Map.of("id","browser-questions","object","chat.completion","created",1,
                        "model",request.path("model").asString(),"choices",List.of(Map.of("index",0,"message",Map.of("role","assistant","content",content),"finish_reason","stop"))));
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);
                try(var output=exchange.getResponseBody()){ output.write(body); }finally{exchange.close();}
                return;
            }
            String answer = "事务保证数据一致性 [S1]。".repeat(12) + "\n\n这是浏览器验收的本地模型回答。";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                for (String part : List.of(answer.substring(0,160), answer.substring(160))) {
                    output.write(("data: " + json.writeValueAsString(Map.of("id", "browser-stream", "object", "chat.completion.chunk",
                            "created", 1, "model", request.path("model").asString(), "choices", List.of(Map.of("index", 0,
                            "delta", Map.of("role", "assistant", "content", part))))) + "\n\n").getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    Thread.sleep(1000);
                }
                output.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8)); output.flush();
            } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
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
