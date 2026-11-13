package com.scnu.interview_guide.common.config;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.openai.core.Timeout;
import com.openai.credential.BearerTokenCredential;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 使用百炼的兼容接口创建 Spring AI 客户端
 */
@Configuration
@RequiredArgsConstructor
public class AiConfig {

    private final AiConfigProperties aiConfig;

    /**
     * 按配置创建网络客户端，由 Spring 在关闭时释放连接资源
     */
    @Bean
    public OpenAIClient openAiClient() {
        Timeout timeout = Timeout.builder()
                .connect(aiConfig.getConnectTimeout())
                .read(aiConfig.getReadTimeout())
                .build();
        ClientOptions options = ClientOptions.Companion.builder()
                .baseUrl(aiConfig.getBaseUrl())
                .apiKey(aiConfig.getApiKey())
                .credential(BearerTokenCredential.create(aiConfig.getApiKey()))
                .timeout(timeout)
                .maxRetries(aiConfig.getMaxRetries())
                .httpClient(SpringAiOpenAiHttpClient.builder().timeout(timeout).build())
                .build();
        return new OpenAIClientImpl(options);
    }

    /**
     * 沿用原项目的模型和温度配置，创建聊天模型
     */
    @Bean
    public OpenAiChatModel chatModel(OpenAIClient openAiClient) {
        return OpenAiChatModel.builder()
                .openAiClient(openAiClient)
                .openAiClientAsync(openAiClient.async())
                .options(OpenAiChatOptions.builder()
                        .model(aiConfig.getModel())
                        .temperature(0.2)
                        .build())
                .build();
    }

    /**
     * 创建供简历分析等业务调用的聊天客户端
     */
    @Bean
    public ChatClient chatClient(OpenAiChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }
}
