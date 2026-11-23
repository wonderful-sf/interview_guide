package com.scnu.interview_guide.infrastructure.ai;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** 管理 Java 到 Python 的内部 JSON 调用。 */
@Component
@Slf4j
public class PythonAiClient {
    private static final Duration RESPONSE_MARGIN = Duration.ofSeconds(5);

    private final PythonAiProperties properties;
    private final RestClient modelTests;
    private final RestClient scoring;
    private final RestClient generation;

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

    public record ChatTestResult(Boolean success, String message, String model) {}
}
