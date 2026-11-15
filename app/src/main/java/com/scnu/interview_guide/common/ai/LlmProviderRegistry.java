package com.scnu.interview_guide.common.ai;

import com.openai.client.OpenAIClient;
import com.scnu.interview_guide.common.config.*;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmProviderEntity;
import com.scnu.interview_guide.modules.llmprovider.mapper.*;
import com.scnu.interview_guide.modules.llmprovider.service.ApiKeyEncryptionService;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.*;
import org.springframework.ai.embedding.*;
import org.springframework.ai.openai.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 默认客户端按每次请求解析数据库选择；缓存按配置快照区分，更新不打断已运行请求。 */
@Component
public class LlmProviderRegistry {
    private final LlmProviderMapper providers;
    private final LlmGlobalSettingMapper settings;
    private final ApiKeyEncryptionService encryption;
    private final AiConfigProperties timeouts;
    private final boolean enabled;
    private final Map<String,ChatClient> chats=new ConcurrentHashMap<>();
    private final Map<String,EmbeddingModel> embeddings=new ConcurrentHashMap<>();
    private final List<OpenAIClient> clients=Collections.synchronizedList(new ArrayList<>());

    public LlmProviderRegistry(LlmProviderMapper providers,LlmGlobalSettingMapper settings,ApiKeyEncryptionService encryption,
            AiConfigProperties timeouts,@Value("${app.ai.providers-enabled:true}") boolean enabled) {
        this.providers=providers;this.settings=settings;this.encryption=encryption;this.timeouts=timeouts;this.enabled=enabled;
    }

    /** 空值与default别名使用当前默认模型；未设置数据库默认时回退原环境配置。 */
    public ChatClient select(String requested,ChatClient fallback) {
        var config=resolve(requested,false);
        if(config==null) return fallback;
        return chats.computeIfAbsent(key(config),unused -> ChatClient.create(chat(config)));
    }

    /** 在进入队列/出题前验证显式选择，不把未知模型静默当默认。 */
    public void validate(String id) { if(id!=null && !id.isBlank() && !id.equals("default")) resolve(id,false); }

    /** 默认ChatClient底层代理，每次同步或流式调用固定一份配置。 */
    public ChatModel routingChatModel(ChatModel fallback) {
        return new ChatModel() {
            private ChatModel target() { var config=resolve(null,false);return config==null ? fallback : chat(config); }
            private Prompt route(Prompt prompt,ChatModel selected) {
                var options=prompt.getOptions() instanceof OpenAiChatOptions nativeOptions ? nativeOptions : getOptions();
                // Spring AI 2.0选项构造器会补gpt-5-mini及SDK超时，必须在调用时写入所选模型和项目超时。
                return new Prompt(prompt.getInstructions(),options.mutate().model(selected.getOptions().getModel())
                        .timeout(timeouts.getRequestTimeout()).maxRetries(timeouts.getMaxRetries()).build());
            }
            @Override public ChatResponse call(Prompt prompt) { var selected=target();return selected.call(route(prompt,selected)); }
            @Override public Flux<ChatResponse> stream(Prompt prompt) { return Flux.defer(() -> {var selected=target();return selected.stream(route(prompt,selected));}); }
            @Override public OpenAiChatOptions getDefaultOptions() { return getOptions(); }
            @Override public OpenAiChatOptions getOptions() { return OpenAiChatOptions.builder().model("routing")
                    .timeout(timeouts.getRequestTimeout()).maxRetries(timeouts.getMaxRetries()).build(); }
        };
    }

    /** 向量默认同样动态解析；维度固定1024，切换时由管理服务使旧向量失效。 */
    public EmbeddingModel routingEmbeddingModel(EmbeddingModel fallback) {
        return new EmbeddingModel() {
            private EmbeddingModel target() {
                var config=resolve(null,true);
                if(config==null) return fallback;
                return embeddings.computeIfAbsent(key(config),unused -> embedding(config));
            }
            @Override public EmbeddingResponse call(EmbeddingRequest request) { return target().call(request); }
            @Override public float[] embed(Document doc) { return target().embed(doc); }
            @Override public String getEmbeddingContent(Document doc) { return fallback.getEmbeddingContent(doc); }
            @Override public int dimensions() { return 1024; }
        };
    }

    /** 手动重载清理可查找缓存，已有模型请求继续使用原客户端直至结束。 */
    public void reload() { chats.clear();chatModels.clear();embeddings.clear(); }
    private final Map<String,ChatModel> chatModels=new ConcurrentHashMap<>();

    /** 数据库没有默认记录时保持现有单模型兼容，不自动调用供应商。 */
    private LlmProviderEntity resolve(String id,boolean embedding) {
        boolean explicit=id!=null && !id.isBlank() && !id.equals("default");
        if(!enabled) {
            if(explicit) throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND);
            return null;
        }
        if(!explicit) { var setting=settings.selectById(1);id=embedding ? setting.getDefaultEmbeddingProviderId() : setting.getDefaultChatProviderId(); }
        if(id==null) return null;
        var config=providers.selectById(id);
        if(config==null) throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND);
        if(embedding && (!Boolean.TRUE.equals(config.getSupportsEmbedding()) || config.getEmbeddingModel()==null
                || !Integer.valueOf(1024).equals(config.getEmbeddingDimensions()))) throw new BusinessException(ErrorCode.PROVIDER_CONFIG_READ_FAILED,"向量供应商必须配置1024维Embedding模型");
        return config;
    }

    /** 配置变更后自动使用新快照，旧缓存不会覆盖新配置。 */
    private String key(LlmProviderEntity p) { return p.getId()+"|"+p.getBaseUrl()+"|"+p.getModel()+"|"+p.getEmbeddingModel()+"|"+p.getEmbeddingDimensions()+"|"+p.getTemperature()+"|"+p.getApiKeyCiphertext(); }
    private OpenAIClient client(LlmProviderEntity p) {
        var client=AiConfig.createClient(p.getBaseUrl(),encryption.decrypt(p.getApiKeyNonce(),p.getApiKeyCiphertext()),timeouts);
        clients.add(client);return client;
    }
    private ChatModel chat(LlmProviderEntity p) {
        return chatModels.computeIfAbsent(key(p),unused -> {
            var client=client(p);
            return OpenAiChatModel.builder().openAiClient(client).openAiClientAsync(client.async())
                    .options(OpenAiChatOptions.builder().model(p.getModel()).temperature(p.getTemperature())
                            .timeout(timeouts.getRequestTimeout()).maxRetries(timeouts.getMaxRetries()).build()).build();
        });
    }
    private EmbeddingModel embedding(LlmProviderEntity p) {
        return OpenAiEmbeddingModel.builder().openAiClient(client(p)).metadataMode(MetadataMode.EMBED)
                .options(OpenAiEmbeddingOptions.builder().model(p.getEmbeddingModel()).dimensions(1024)
                        .encodingFormat(OpenAiEmbeddingOptions.EncodingFormat.FLOAT).timeout(timeouts.getRequestTimeout()).maxRetries(0).build()).build();
    }
    @PreDestroy public void close() { synchronized(clients) { clients.forEach(OpenAIClient::close);clients.clear(); } }
}
