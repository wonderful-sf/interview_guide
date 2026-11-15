package com.scnu.interview_guide.common.config;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.openai.core.Timeout;
import com.openai.credential.BearerTokenCredential;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 沿用原项目的 OpenAiEmbeddingModel，直接连接配置中的兼容接口。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.embedding", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(EmbeddingConfigProperties.class)
public class EmbeddingConfig {

    /** 创建向量模型专用连接，关闭应用时由 Spring 释放资源。 */
    @Bean
    public OpenAIClient embeddingOpenAiClient(EmbeddingConfigProperties properties) {
        Timeout timeout = Timeout.builder()
                .connect(Duration.ofSeconds(10))
                .read(Duration.ofSeconds(180))
                .write(Duration.ofSeconds(30))
                .request(Duration.ofSeconds(180))
                .build();
        ClientOptions options = ClientOptions.Companion.builder()
                .baseUrl(properties.getBaseUrl())
                .apiKey(properties.getApiKey())
                .credential(BearerTokenCredential.create(properties.getApiKey()))
                .timeout(timeout)
                .maxRetries(0)
                .httpClient(SpringAiOpenAiHttpClient.builder().timeout(timeout).build())
                .build();
        return new OpenAIClientImpl(options);
    }

    /** 创建可注入知识库服务的模型；创建 Bean 本身不会请求远程接口。 */
    @Bean
    public org.springframework.ai.embedding.EmbeddingModel embeddingModel(
            @Qualifier("embeddingOpenAiClient") OpenAIClient client,
            EmbeddingConfigProperties properties,org.springframework.beans.factory.ObjectProvider<com.scnu.interview_guide.common.ai.LlmProviderRegistry> providers) {
        var model=OpenAiEmbeddingModel.builder()
                .openAiClient(client)
                .metadataMode(MetadataMode.EMBED)
                .options(OpenAiEmbeddingOptions.builder()
                        .model(properties.getModel())
                        .dimensions(properties.getDimensions())
                        .encodingFormat(OpenAiEmbeddingOptions.EncodingFormat.FLOAT)
                        .timeout(Duration.ofSeconds(180))
                        .maxRetries(0)
                        .build())
                .build();
        var registry=providers.getIfAvailable();
        return registry==null ? model : registry.routingEmbeddingModel(model);
    }
}
