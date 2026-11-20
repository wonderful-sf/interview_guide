package com.scnu.interview_guide.common.config;

import com.scnu.interview_guide.common.ai.LlmProviderRegistry;
import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.openai.core.Timeout;
import com.openai.credential.BearerTokenCredential;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * 使用百炼的兼容接口创建 Spring AI 客户端
 */
@Configuration
@RequiredArgsConstructor
@Slf4j
public class AiConfig {

    private final AiConfigProperties aiConfig;

    /**
     * 按配置创建网络客户端，由 Spring 在关闭时释放连接资源
     */
    @Bean
    @Lazy
    public OpenAIClient openAiClient() {
        if (!aiConfig.hasConnection()) {
            throw new IllegalStateException("请配置文字模型地址、API Key 和模型名称");
        }
        return createClient(aiConfig.getBaseUrl(),aiConfig.getApiKey(),aiConfig);
    }

    /** 环境模型与动态供应商使用同一网络配置，防止恢复为SDK默认一分钟超时。 */
    public static OpenAIClient createClient(String baseUrl,String apiKey,AiConfigProperties aiConfig) {
        Timeout timeout = Timeout.builder()
                .connect(aiConfig.getConnectTimeout())
                .read(aiConfig.getReadTimeout())
                .write(aiConfig.getWriteTimeout())
                .request(aiConfig.getRequestTimeout())
                .build();
        SpringAiOpenAiHttpClient httpClient = SpringAiOpenAiHttpClient.builder()
                .timeout(timeout)
                .interceptor(chain -> {
                    long started = System.nanoTime();
                    try {
                        return chain.proceed(chain.request());
                    } catch (java.io.IOException error) {
                        // 只记录耗时、实际超时值和异常类型，不输出 URL、请求体或异常消息。
                        log.warn("AI 网络调用失败: elapsedMs={}, connectMs={}, readMs={}, writeMs={}, callMs={}, causes={}",
                                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                                chain.connectTimeoutMillis(), chain.readTimeoutMillis(), chain.writeTimeoutMillis(),
                                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(chain.call().timeout().timeoutNanos()),
                                com.scnu.interview_guide.common.log.ErrorLogSanitizer.causeTypes(error));
                        throw error;
                    }
                }).build();
        var actualClient = httpClient.getOkHttpClient();
        log.info("AI 客户端超时已配置: connectMs={}, readMs={}, writeMs={}, callMs={}, maxRetries={}",
                actualClient.connectTimeoutMillis(), actualClient.readTimeoutMillis(), actualClient.writeTimeoutMillis(),
                actualClient.callTimeoutMillis(), aiConfig.getMaxRetries());
        ClientOptions options = ClientOptions.Companion.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .credential(BearerTokenCredential.create(apiKey))
                .timeout(timeout)
                .maxRetries(aiConfig.getMaxRetries())
                .httpClient(httpClient)
                .build();
        return new OpenAIClientImpl(options);
    }

    /**
     * 沿用原项目的模型和温度配置，创建聊天模型
     */
    @Bean
    @Lazy
    public OpenAiChatModel chatModel(@Qualifier("openAiClient") OpenAIClient openAiClient) {
        return OpenAiChatModel.builder()
                .openAiClient(openAiClient)
                .openAiClientAsync(openAiClient.async())
                .options(OpenAiChatOptions.builder()
                        .model(aiConfig.getModel())
                        .timeout(aiConfig.getRequestTimeout())
                        .maxRetries(aiConfig.getMaxRetries())
                        .temperature(0.2)
                        .build())
                .build();
    }

    /**
     * 创建供简历分析等业务调用的聊天客户端
     */
    @Bean
    public ChatClient chatClient(ObjectProvider<OpenAiChatModel> chatModels, ObjectProvider<LlmProviderRegistry> providers) {
        var registry = providers.getIfAvailable();
        return ChatClient.builder(registry == null ? chatModels.getObject()
                : registry.routingChatModel(() -> aiConfig.hasConnection() ? chatModels.getObject() : null)).build();
    }
}
