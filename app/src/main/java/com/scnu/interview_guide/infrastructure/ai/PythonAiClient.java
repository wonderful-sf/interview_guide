package com.scnu.interview_guide.infrastructure.ai;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** 管理 Java 到 Python 的内部 JSON 调用。 */
@Component
@Slf4j
public class PythonAiClient {
    private static final Duration RESPONSE_MARGIN = Duration.ofSeconds(5);
    private static final int ERROR_BODY_LIMIT = 4096;
    private static final String ASSISTANT_PATH = "/internal/v1/ai/assistant";
    /** Java 与 Python 共用的内部服务令牌请求头；未配置令牌时不发送。 */
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(Bearer +|[\\\"']?(?:api[_-]?key|password|token)[\\\"']?\\s*[:=]\\s*[\\\"']?)[^\\s\\\"',}]+");

    private final PythonAiProperties properties;
    private final AiServiceProperties service;
    private final RestClient modelTests;
    private final RestClient scoring;
    private final RestClient generation;
    private final RestClient vectors;
    private final WebClient streams;
    private final JsonMapper json = JsonMapper.builder().build();

    public PythonAiClient(PythonAiProperties properties, AiServiceProperties service) {
        this.properties = properties;
        this.service = service;
        Assert.hasText(properties.getBaseUrl(), "Python AI 服务地址不能为空");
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

    /** 请求 Python 评分，业务侧使用原任务执行标识校验写入。 */
    public ResumeAnalysisResult analyzeResume(String resumeText, String attemptId) {
        var request = new ResumeAnalysisRequest(properties.getResumeAnalysisTimeout().toMillis(), resumeText, attemptId);
        return post(scoring, "/internal/v1/ai/resume-analysis", request, ResumeAnalysisResult.class);
    }

    /** 向指定的文字 AI 功能提交上下文，并读取其业务 DTO。 */
    public <T> T generate(String operation, Map<String, ?> input, Class<T> type) {
        var request = new GenerationRequest(properties.getTextGenerationTimeout().toMillis(), input);
        return post(generation, "/internal/v1/ai/" + operation, request, type);
    }

    /** 通过已校验的内部路径调用 Python JSON 接口，供新增 AI 模块复用统一令牌和错误处理。 */
    public <T> T internalRequest(HttpMethod method, String path, Object input, Class<T> type) {
        requireInternalPath(path);
        return exchange(generation, method, path, input, type, false);
    }

    /** 调用 Python 内部流式接口并保留 SSE 事件名与 JSON 数据。 */
    public Flux<ServerSentEvent<JsonNode>> internalStream(String path, Object body) {
        requireInternalPath(path);
        return Flux.defer(() -> {
            String requestId = UUID.randomUUID().toString();
            Duration timeout = properties.getTextGenerationTimeout();
            var request = streams.post().uri(path).header("X-Request-Id", requestId);
            if (service.isTokenEnabled()) request.header(INTERNAL_TOKEN_HEADER, service.trimmedToken());
            return request.contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                    .bodyValue(body).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), response ->
                            DataBufferUtils.join(DataBufferUtils.takeUntilByteCount(
                                            response.bodyToFlux(DataBuffer.class), ERROR_BODY_LIMIT))
                                    .map(buffer -> {
                                        try {
                                            byte[] bytes = new byte[buffer.readableByteCount()];
                                            buffer.read(bytes);
                                            return bytes;
                                        } finally {
                                            DataBufferUtils.release(buffer);
                                        }
                                    })
                                    .defaultIfEmpty(new byte[0])
                                    .map(bytes -> upstreamFailure(requestId, path, response.statusCode().value(), bytes)))
                    .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {})
                    .timeout(timeout.plus(RESPONSE_MARGIN))
                    .map(event -> {
                        try {
                            JsonNode data = event.data() == null || event.data().isBlank()
                                    ? null : json.readTree(event.data());
                            var frame = ServerSentEvent.<JsonNode>builder(data);
                            if (event.event() != null) frame.event(event.event());
                            if (event.id() != null) frame.id(event.id());
                            if (event.retry() != null) frame.retry(event.retry());
                            return frame.build();
                        } catch (Exception error) {
                            throw new IllegalStateException("Python AI 返回无效的流式 JSON", error);
                        }
                    })
                    .doOnError(error -> log.warn("Python AI 内部流式请求失败: requestId={}, path={}", requestId, path, error));
        });
    }

    private static void requireInternalPath(String path) {
        Assert.hasText(path, "Python AI 内部路径不能为空");
        Assert.isTrue(path.startsWith("/internal/v1/") && !path.contains("..")
                        && !path.contains("?") && !path.contains("#"),
                "Python AI 路径必须是固定的内部 API 路径");
    }

    /** 读取知识库回答的 SSE，只有明确结束才允许上层提交成功消息。 */
    public Flux<String> streamKnowledgeAnswer(Map<String, ?> input) {
        return Flux.defer(() -> {
            var complete = new AtomicBoolean();
            String requestId = UUID.randomUUID().toString();
            String path = "/internal/v1/ai/knowledge-answer-stream";
            Duration timeout = properties.getTextGenerationTimeout();
            var request = new GenerationRequest(timeout.toMillis(), input);
            var streamRequest = streams.post().uri(path)
                    .header("X-Request-Id", requestId);
            if (service.isTokenEnabled()) streamRequest.header(INTERNAL_TOKEN_HEADER, service.trimmedToken());
            return streamRequest
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                    .bodyValue(request).retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), response ->
                            DataBufferUtils.join(DataBufferUtils.takeUntilByteCount(
                                            response.bodyToFlux(DataBuffer.class), ERROR_BODY_LIMIT))
                                    .map(buffer -> {
                                        try {
                                            byte[] body = new byte[buffer.readableByteCount()];
                                            buffer.read(body);
                                            return body;
                                        } finally {
                                            DataBufferUtils.release(buffer);
                                        }
                                    })
                                    .defaultIfEmpty(new byte[0])
                                    .map(body -> upstreamFailure(requestId, path, response.statusCode().value(), body)))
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
                    .doOnError(error -> log.warn("Python AI 流式请求失败: requestId={}", requestId, error))
                    .onErrorMap(error -> new IllegalStateException("请求 Python AI 回答失败", error));
        });
    }

    /** 按当前分块策略将文档切分成带来源的文本。 */
    public List<VectorChunk> splitKnowledgeDocument(SplitRequest request) {
        return post(vectors, "/internal/v1/ai/knowledge-split", request, ChunkResult.class).chunks();
    }

    /** 开始求职助手对话，保留 Python SSE 的事件名。 */
    public Flux<ServerSentEvent<JsonNode>> streamCandidateAssistant(
            String threadId, Long accountId, String question, List<Map<String, String>> history) {
        return assistantStream("/candidate/stream", new GenerationRequest(assistantTimeout().toMillis(),
                Map.of("threadId", threadId, "accountId", accountId, "question", question, "history", history)));
    }

    /** 使用扁平请求体恢复已暂停的求职助手会话。 */
    public Flux<ServerSentEvent<JsonNode>> resumeCandidateAssistant(
            String threadId, Long accountId, String decision, String difficulty, Integer questionCount) {
        return assistantStream("/candidate/resume", new CandidateResumeRequest(
                assistantTimeout().toMillis(), threadId, accountId, decision, difficulty, questionCount));
    }

    /** 开始招聘助手对话，与求职助手共用同一套 SSE 事件。 */
    public Flux<ServerSentEvent<JsonNode>> streamHrAssistant(
            String threadId, Long accountId, String question, List<Map<String, String>> history) {
        return assistantStream("/hr/stream", new GenerationRequest(assistantTimeout().toMillis(),
                Map.of("threadId", threadId, "accountId", accountId, "question", question, "history", history)));
    }

    /** 恢复已暂停的招聘助手会话，可携带 HR 在确认卡修改后的岗位和招呼语。 */
    public Flux<ServerSentEvent<JsonNode>> resumeHrAssistant(
            String threadId, Long accountId, String decision, Long jobId, String greeting) {
        return assistantStream("/hr/resume", new HrResumeRequest(
                assistantTimeout().toMillis(), threadId, accountId, decision, jobId, greeting));
    }

    /** 清理已删除助手会话的 Checkpoint。 */
    public void deleteAssistantThread(String threadId) {
        exchange(modelTests, HttpMethod.DELETE, ASSISTANT_PATH + "/threads/" + threadId, null, Void.class, false);
    }

    private Duration assistantTimeout() {
        return properties.getTextGenerationTimeout().compareTo(Duration.ofSeconds(165)) > 0
                ? Duration.ofSeconds(165) : properties.getTextGenerationTimeout();
    }

    private Flux<ServerSentEvent<JsonNode>> assistantStream(String path, Object body) {
        return Flux.defer(() -> {
            String requestId = UUID.randomUUID().toString();
            return streams.post().uri(ASSISTANT_PATH + path)
                    .header("X-Request-Id", requestId)
                    .headers(headers -> {
                        if (service.isTokenEnabled()) headers.set(INTERNAL_TOKEN_HEADER, service.trimmedToken());
                    })
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                    .bodyValue(body).retrieve()
                    .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {})
                    .timeout(assistantTimeout().plus(RESPONSE_MARGIN))
                    .filter(event -> event.event() != null && event.data() != null)
                    .map(event -> ServerSentEvent.builder(json.readTree(event.data())).event(event.event()).build())
                    .doOnError(error -> log.warn("Python 助手流式请求失败: requestId={}, path={}, errorType={}",
                            requestId, path, error.getClass().getSimpleName()));
        });
    }

    /** 写入同一批次的待激活向量，Python 不修改文档任务状态。 */
    public void storeKnowledgeVectors(String kbId, String jobId, String attemptId, List<VectorChunk> chunks) {
        var request = new VectorBatch(properties.getVectorTimeout().toMillis(), kbId, jobId, attemptId, chunks);
        var result = post(vectors, "/internal/v1/ai/knowledge-vectors", request, StoredChunks.class);
        if (result.chunkCount() != chunks.size()) {
            throw new IllegalStateException("Python 向量写入数量与批次不一致");
        }
    }

    /** 在 Java 已校验的范围内检索正式向量。 */
    public List<VectorChunk> searchKnowledgeVectors(String query, List<Long> kbIds, int topK, double minScore) {
        return searchKnowledgeVectors(query, kbIds, topK, minScore, List.of());
    }

    /** 把可选多轮历史交给共享 CRAG 检索，响应仍为原 chunks 契约。 */
    public List<VectorChunk> searchKnowledgeVectors(String query, List<Long> kbIds, int topK, double minScore,
                                                   List<?> history) {
        return searchKnowledgeVectors(query, kbIds, topK, minScore, history, false);
    }

    public List<VectorChunk> searchKnowledgeVectors(String query, List<Long> kbIds, int topK, double minScore,
                                                   List<?> history, boolean skipRewrite) {
        var request = new VectorQuery(properties.getVectorTimeout().toMillis(), query, kbIds, topK, minScore,
                history == null ? List.of() : history, skipRewrite);
        return post(vectors, "/internal/v1/ai/knowledge-vector-search", request, ChunkResult.class).chunks();
    }

    /** 调用模型配置接口，只接收掩码、业务状态和任务标识。 */
    public <T> T providerRequest(HttpMethod method, String path, Object input, Class<T> type) {
        return exchange(modelTests, method, "/internal/v1/providers" + path, input, type, true);
    }

    /** 测试 Python 保存的模型连接。 */
    public <T> T probeProvider(String path, Class<T> type) {
        var options = new ProbeRequest(properties.getModelTestTimeout().toMillis());
        return exchange(modelTests, HttpMethod.POST, "/internal/v1/providers" + path, options, type, true);
    }

    /** 判断后台向量任务是否有可用的模型设置。 */
    public boolean embeddingConfigured() {
        try {
            return providerRequest(HttpMethod.GET, "/embedding/availability", null, EmbeddingAvailability.class).available();
        } catch (BusinessException error) {
            log.warn("读取 Python 向量配置状态失败: code={}", error.getErrorCode().getCode());
            return false;
        }
    }

    private RestClient client(HttpClient http, Duration modelTimeout) {
        Assert.isTrue(modelTimeout.toMillis() > 0, "Python 模型超时必须为正数");
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(modelTimeout.plus(RESPONSE_MARGIN));
        return RestClient.builder().baseUrl(properties.getBaseUrl()).requestFactory(factory).build();
    }

    private <T> T post(RestClient client, String path, Object payload, Class<T> resultType) {
        return exchange(client, HttpMethod.POST, path, payload, resultType, false);
    }

    private <T> T exchange(RestClient client, HttpMethod method, String path, Object payload,
                           Class<T> resultType, boolean providerRequest) {
        String requestId = UUID.randomUUID().toString();
        try {
            var request = client.method(method).uri(path)
                    .header("X-Request-Id", requestId);
            if (service.isTokenEnabled()) request.header(INTERNAL_TOKEN_HEADER, service.trimmedToken());
            if (payload != null) request.contentType(MediaType.APPLICATION_JSON).body(payload);
            T result = request.retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (ignored, response) -> {
                        byte[] body = response.getBody().readNBytes(ERROR_BODY_LIMIT);
                        var failure = upstreamFailure(requestId, path, response.getStatusCode().value(), body);
                        if (providerRequest) {
                            if (response.getStatusCode().value() == 422) {
                                throw new BusinessException(ErrorCode.BAD_REQUEST, "模型配置字段无效，请检查 Base URL 和模型参数");
                            }
                            throw providerFailure(body);
                        }
                        throw failure;
                    })
                    .body(resultType);
            if (result == null && resultType != Void.class) throw new IllegalStateException("Python AI 响应为空");
            log.debug("Python AI 请求完成: requestId={}, path={}", requestId, path);
            return result;
        } catch (RestClientException error) {
            log.warn("Python AI 请求异常: requestId={}, path={}", requestId, path, error);
            if (providerRequest) throw new BusinessException(ErrorCode.PROVIDER_CONFIG_READ_FAILED, "无法连接 Python AI 服务");
            throw new IllegalStateException("请求 Python AI 服务失败", error);
        }
    }

    private IllegalStateException upstreamFailure(String requestId, String path, int status, byte[] body) {
        String preview = CREDENTIAL.matcher(new String(body, StandardCharsets.UTF_8)).replaceAll("$1[redacted]")
                .replace("\r", "\\r").replace("\n", "\\n");
        log.warn("Python AI 请求失败: requestId={}, path={}, status={}, body={}", requestId, path, status, preview);
        return new IllegalStateException("Python AI 返回 HTTP " + status);
    }

    private BusinessException providerFailure(byte[] payload) {
        try {
            var detail = json.readTree(payload).path("detail");
            var error = switch (detail.path("code").asInt()) {
                case 400 -> ErrorCode.BAD_REQUEST;
                case 11001 -> ErrorCode.PROVIDER_NOT_FOUND;
                case 11002 -> ErrorCode.PROVIDER_ALREADY_EXISTS;
                case 11004 -> ErrorCode.PROVIDER_CONFIG_READ_FAILED;
                case 11005 -> ErrorCode.PROVIDER_CONFIG_WRITE_FAILED;
                case 11007 -> ErrorCode.PROVIDER_DEFAULT_CANNOT_DELETE;
                default -> null;
            };
            if (error == null) return new BusinessException(ErrorCode.PROVIDER_CONFIG_READ_FAILED);
            String message = detail.path("message").asText();
            if (message.isBlank() || message.length() > 160) return new BusinessException(error);
            return new BusinessException(error, message);
        } catch (RuntimeException error) {
            return new BusinessException(ErrorCode.PROVIDER_CONFIG_READ_FAILED, "Python AI 返回无效的模型配置响应");
        }
    }

    private record ProbeRequest(long timeoutMs) {}

    private record ResumeAnalysisRequest(long timeoutMs, String resumeText, String attemptId) {}

    private record GenerationRequest(long timeoutMs, Map<String, ?> input) {}

    private record CandidateResumeRequest(long timeoutMs, String threadId, Long accountId, String decision,
                                          String difficulty, Integer questionCount) {}

    private record HrResumeRequest(long timeoutMs, String threadId, Long accountId, String decision,
                                   Long jobId, String greeting) {}

    public record SplitRequest(String kbId, String sourceName, String sourceFilename, String text,
                               int chunkSize, int chunkOverlap, int minChunkLengthToEmbed, int maxNumChunks) {}

    private record VectorBatch(long timeoutMs, String kbId, String jobId,
                               String attemptId, List<VectorChunk> chunks) {}

    private record VectorQuery(long timeoutMs, String query, List<Long> kbIds,
                               int topK, double minScore, List<?> history, boolean skipRewrite) {}

    private record ChunkResult(List<VectorChunk> chunks) {}

    private record StoredChunks(int chunkCount) {}

    private record EmbeddingAvailability(boolean available) {}

    public record TextResult(String text) {}

    private record StreamEvent(String event, String text) {}
}
