package com.scnu.interview_guide.infrastructure.ai;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** 管理 Java 到 Python 的内部 JSON 调用。 */
@Component
@Slf4j
public class PythonAiClient {
    private static final Duration RESPONSE_MARGIN = Duration.ofSeconds(5);

    private final PythonAiProperties properties;
    private final RestClient modelTests;
    private final RestClient scoring;
    private final RestClient generation;
    private final RestClient vectors;
    private final WebClient streams;

    public PythonAiClient(PythonAiProperties properties) {
        this.properties = properties;
        if (properties.isModelTestEnabled() || properties.isResumeAnalysisEnabled()) {
            Assert.hasText(properties.getBaseUrl(), "Python AI 服务地址不能为空");
            Assert.hasText(properties.getServiceToken(), "启用 Python AI 需要配置 HIREU_AI_SERVICE_TOKEN");
        }
        var http = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.modelTests = client(http, properties.getModelTestTimeout());
        this.scoring = client(http, properties.getResumeAnalysisTimeout());
        this.generation = client(http, properties.getTextGenerationTimeout());
        this.vectors = client(http, properties.getVectorTimeout());
        this.streams = WebClient.builder().clientConnector(new JdkClientHttpConnector(http))
                .baseUrl(properties.getBaseUrl()).build();
    }

    /** 测试调用方选定的文字模型。 */
    public ChatTestResult testChatModel(ChatModelConnection connection) {
        var request = new ChatTestRequest(connection, properties.getModelTestTimeout().toMillis());
        var result = post(modelTests, "/internal/v1/providers/chat/test", request, ChatTestResult.class);
        if (result.success() == null || result.message() == null || !connection.model().equals(result.model())) {
            throw new IllegalStateException("Python 模型测试响应格式无效");
        }
        return result;
    }

    /** 请求 Python 评分，业务侧使用原任务执行标识校验写入。 */
    public ResumeAnalysisResult analyzeResume(String resumeText, String attemptId, ChatModelConnection connection) {
        var request = new ResumeAnalysisRequest(connection, properties.getResumeAnalysisTimeout().toMillis(),
                resumeText, attemptId);
        return post(scoring, "/internal/v1/ai/resume-analysis", request, ResumeAnalysisResult.class);
    }

    /** 向指定的文字 AI 功能提交上下文，并读取其业务 DTO。 */
    public <T> T generate(String operation, Map<String, ?> input, ChatModelConnection connection, Class<T> type) {
        var request = new GenerationRequest(connection, properties.getTextGenerationTimeout().toMillis(), input);
        return post(generation, "/internal/v1/ai/" + operation, request, type);
    }

    /** 读取知识库回答的 SSE，只有明确结束才允许上层提交成功消息。 */
    public Flux<String> streamKnowledgeAnswer(Map<String, ?> input, ChatModelConnection connection) {
        return Flux.defer(() -> {
            var complete = new AtomicBoolean();
            String requestId = UUID.randomUUID().toString();
            Duration timeout = properties.getTextGenerationTimeout();
            var request = new GenerationRequest(connection, timeout.toMillis(), input);
            return streams.post().uri("/internal/v1/ai/knowledge-answer-stream")
                    .header("X-Request-Id", requestId)
                    .headers(headers -> headers.setBearerAuth(properties.getServiceToken()))
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                    .bodyValue(request).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(),
                            response -> Mono.error(new IllegalStateException("Python AI 返回错误")))
                    .bodyToFlux(StreamEvent.class).timeout(timeout.plus(RESPONSE_MARGIN))
                    .<String>handle((event, sink) -> {
                        if ("done".equals(event.event())) {
                            complete.set(true);
                            sink.complete();
                        } else if ("chunk".equals(event.event()) && event.text() != null) {
                            sink.next(event.text());
                        } else {
                            sink.error(new IllegalStateException("Python AI 回答失败"));
                        }
                    })
                    .concatWith(Flux.defer(() -> complete.get() ? Flux.empty()
                            : Flux.error(new IllegalStateException("Python AI 回答提前结束"))))
                    .doOnError(error -> log.warn("Python AI 流式请求失败: requestId={}, causes={}",
                            requestId, ErrorLogSanitizer.causeTypes(error)))
                    .onErrorMap(error -> new IllegalStateException("请求 Python AI 回答失败"));
        });
    }

    /** 按当前分块策略将文档切分成带来源的文本。 */
    public List<VectorChunk> splitKnowledgeDocument(SplitRequest request) {
        return post(vectors, "/internal/v1/ai/knowledge-split", request, ChunkResult.class).chunks();
    }

    /** 写入同一批次的待激活向量，Python 不修改文档任务状态。 */
    public void storeKnowledgeVectors(String kbId, String jobId, String attemptId, List<VectorChunk> chunks,
                                      EmbeddingModelConnection connection) {
        var request = new VectorBatch(connection, properties.getVectorTimeout().toMillis(), kbId, jobId, attemptId, chunks);
        var result = post(vectors, "/internal/v1/ai/knowledge-vectors", request, StoredChunks.class);
        if (result.chunkCount() != chunks.size()) {
            throw new IllegalStateException("Python 向量写入数量与批次不一致");
        }
    }

    /** 在 Java 已校验的范围内检索正式向量。 */
    public List<VectorChunk> searchKnowledgeVectors(String query, List<String> kbIds, int topK, double minScore,
                                                     EmbeddingModelConnection connection) {
        var request = new VectorQuery(connection, properties.getVectorTimeout().toMillis(), query, kbIds, topK, minScore);
        return post(vectors, "/internal/v1/ai/knowledge-vector-search", request, ChunkResult.class).chunks();
    }

    private RestClient client(HttpClient http, Duration modelTimeout) {
        Assert.isTrue(modelTimeout.toMillis() > 0, "Python 模型超时必须为正数");
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(modelTimeout.plus(RESPONSE_MARGIN));
        return RestClient.builder().baseUrl(properties.getBaseUrl()).requestFactory(factory).build();
    }

    private <T> T post(RestClient client, String path, Object payload, Class<T> resultType) {
        String requestId = UUID.randomUUID().toString();
        try {
            T result = client.post().uri(path)
                    .header("X-Request-Id", requestId)
                    .headers(headers -> headers.setBearerAuth(properties.getServiceToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        log.warn("Python AI 请求失败: requestId={}, path={}, status={}",
                                requestId, path, response.getStatusCode().value());
                        throw new IllegalStateException("Python AI 返回错误");
                    })
                    .body(resultType);
            if (result == null) throw new IllegalStateException("Python AI 响应为空");
            log.debug("Python AI 请求完成: requestId={}, path={}", requestId, path);
            return result;
        } catch (RestClientException error) {
            log.warn("Python AI 请求异常: requestId={}, path={}, causes={}",
                    requestId, path, ErrorLogSanitizer.causeTypes(error));
            throw new IllegalStateException("请求 Python AI 服务失败");
        }
    }

    private record ChatTestRequest(ChatModelConnection modelConfig, long timeoutMs) {}

    private record ResumeAnalysisRequest(ChatModelConnection modelConfig, long timeoutMs,
                                         String resumeText, String attemptId) {}

    private record GenerationRequest(ChatModelConnection modelConfig, long timeoutMs, Map<String, ?> input) {}

    public record SplitRequest(String kbId, String sourceName, String sourceFilename, String text,
                               int chunkSize, int minChunkSizeChars, int minChunkLengthToEmbed, int maxNumChunks,
                               boolean keepSeparator, List<String> punctuationMarks, String strategyVersion) {}

    private record VectorBatch(EmbeddingModelConnection modelConfig, long timeoutMs, String kbId, String jobId,
                               String attemptId, List<VectorChunk> chunks) {}

    private record VectorQuery(EmbeddingModelConnection modelConfig, long timeoutMs, String query, List<String> kbIds,
                               int topK, double minScore) {}

    private record ChunkResult(List<VectorChunk> chunks) {}

    private record StoredChunks(int chunkCount) {}

    public record ChatTestResult(Boolean success, String message, String model) {}

    public record TextResult(String text) {}

    private record StreamEvent(String event, String text) {}
}
