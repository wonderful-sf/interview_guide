package com.scnu.interview_guide.common.ai;

import com.openai.client.OpenAIClient;
import com.scnu.interview_guide.common.config.AiConfig;
import com.scnu.interview_guide.common.config.AiConfigProperties;
import com.scnu.interview_guide.common.config.EmbeddingConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmEmbeddingSettingEntity;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmProviderEntity;
import com.scnu.interview_guide.modules.llmprovider.mapper.LlmEmbeddingSettingMapper;
import com.scnu.interview_guide.modules.llmprovider.mapper.LlmProviderMapper;
import com.scnu.interview_guide.modules.llmprovider.service.ApiKeyEncryptionService;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 每次调用解析平台默认配置，按配置快照复用客户端。 */
@Component
public class LlmProviderRegistry {
    public static final int GLOBAL_SETTINGS_ID = 1;
    public static final int VECTOR_DIMENSIONS = 1024;

    private final LlmProviderMapper providers;
    private final LlmEmbeddingSettingMapper embeddingSettings;
    private final ApiKeyEncryptionService encryption;
    private final AiConfigProperties timeouts;
    private final ObjectProvider<EmbeddingConfigProperties> environmentEmbedding;
    private final boolean enabled;
    private final Map<LlmProviderEntity, ChatModel> chats = new ConcurrentHashMap<>();
    private final Map<LlmEmbeddingSettingEntity, EmbeddingModel> embeddings = new ConcurrentHashMap<>();
    private final List<OpenAIClient> clients = Collections.synchronizedList(new ArrayList<>());

    public LlmProviderRegistry(LlmProviderMapper providers, LlmEmbeddingSettingMapper embeddingSettings,
                               ApiKeyEncryptionService encryption, AiConfigProperties timeouts,
                               ObjectProvider<EmbeddingConfigProperties> environmentEmbedding,
                               @Value("${app.ai.providers-enabled:true}") boolean enabled) {
        this.providers = providers;
        this.embeddingSettings = embeddingSettings;
        this.encryption = encryption;
        this.timeouts = timeouts;
        this.environmentEmbedding = environmentEmbedding;
        this.enabled = enabled;
    }

    /** 同步、流式与后台任务都从同一默认文字配置解析。 */
    public ChatModel routingChatModel(Supplier<ChatModel> fallback) {
        return new ChatModel() {
            private ChatModel target() {
                var configuration = enabled ? providers.findDefaultChat() : null;
                var model = configuration == null ? fallback.get()
                        : chats.computeIfAbsent(configuration, LlmProviderRegistry.this::chat);
                if (model == null) throw missing("请由管理员配置平台默认文字模型");
                return model;
            }

            private Prompt route(Prompt prompt, ChatModel selected) {
                var options = prompt.getOptions() instanceof OpenAiChatOptions nativeOptions ? nativeOptions : getOptions();
                var targetOptions = (OpenAiChatOptions) selected.getOptions();
                return new Prompt(prompt.getInstructions(), options.mutate()
                        .model(targetOptions.getModel())
                        .temperature(targetOptions.getTemperature())
                        .timeout(timeouts.getRequestTimeout())
                        .maxRetries(timeouts.getMaxRetries()).build());
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                var selected = target();
                return selected.call(route(prompt, selected));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> {
                    var selected = target();
                    return selected.stream(route(prompt, selected));
                });
            }

            @Override
            public OpenAiChatOptions getDefaultOptions() { return getOptions(); }

            @Override
            public OpenAiChatOptions getOptions() {
                return OpenAiChatOptions.builder().model("routing")
                        .timeout(timeouts.getRequestTimeout()).maxRetries(timeouts.getMaxRetries()).build();
            }
        };
    }

    /** 排队前检查是否已配置向量入口。 */
    public boolean embeddingConfigured() {
        return (enabled && embeddingSettings.selectById(GLOBAL_SETTINGS_ID) != null)
                || environmentEmbedding.getIfAvailable() != null;
    }

    /** 检索与向量化使用同一份独立向量配置。 */
    public EmbeddingModel routingEmbeddingModel(Supplier<EmbeddingModel> fallback) {
        return new EmbeddingModel() {
            private EmbeddingModel target() {
                var configuration = embeddingSettings.selectById(GLOBAL_SETTINGS_ID);
                var model = configuration == null ? fallback.get()
                        : embeddings.computeIfAbsent(configuration, LlmProviderRegistry.this::embedding);
                if (model == null) throw missing("请由管理员配置知识库向量模型");
                return model;
            }

            @Override
            public EmbeddingResponse call(EmbeddingRequest request) { return target().call(request); }

            @Override
            public float[] embed(Document document) { return target().embed(document); }

            @Override
            public String getEmbeddingContent(Document document) { return document.getFormattedContent(MetadataMode.EMBED); }

            @Override
            public int dimensions() { return VECTOR_DIMENSIONS; }
        };
    }

    /** 清理客户端查找缓存，运行中的调用继续使用已经选定的客户端。 */
    public void reload() {
        chats.clear();
        embeddings.clear();
    }

    private BusinessException missing(String message) {
        return new BusinessException(ErrorCode.PROVIDER_NOT_FOUND, message);
    }

    private OpenAIClient client(String url, String nonce, String ciphertext) {
        var client = AiConfig.createClient(url, encryption.decrypt(nonce, ciphertext), timeouts);
        clients.add(client);
        return client;
    }

    private ChatModel chat(LlmProviderEntity configuration) {
        var client = client(configuration.getBaseUrl(), configuration.getApiKeyNonce(), configuration.getApiKeyCiphertext());
        return OpenAiChatModel.builder().openAiClient(client).openAiClientAsync(client.async())
                .options(OpenAiChatOptions.builder().model(configuration.getModel()).temperature(configuration.getTemperature())
                        .timeout(timeouts.getRequestTimeout()).maxRetries(timeouts.getMaxRetries()).build())
                .build();
    }

    private EmbeddingModel embedding(LlmEmbeddingSettingEntity configuration) {
        return OpenAiEmbeddingModel.builder()
                .openAiClient(client(configuration.getBaseUrl(), configuration.getApiKeyNonce(), configuration.getApiKeyCiphertext()))
                .metadataMode(MetadataMode.EMBED)
                .options(OpenAiEmbeddingOptions.builder().model(configuration.getModel()).dimensions(VECTOR_DIMENSIONS)
                        .encodingFormat(OpenAiEmbeddingOptions.EncodingFormat.FLOAT)
                        .timeout(timeouts.getRequestTimeout()).maxRetries(0).build())
                .build();
    }

    @PreDestroy
    public void close() {
        synchronized (clients) {
            clients.forEach(OpenAIClient::close);
            clients.clear();
        }
    }
}
