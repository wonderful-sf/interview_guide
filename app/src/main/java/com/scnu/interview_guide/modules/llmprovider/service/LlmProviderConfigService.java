package com.scnu.interview_guide.modules.llmprovider.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.common.ai.LlmProviderRegistry;
import com.scnu.interview_guide.common.config.AiConfigProperties;
import com.scnu.interview_guide.common.config.EmbeddingConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.ChatModelConnection;
import com.scnu.interview_guide.infrastructure.ai.EmbeddingModelConnection;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiProperties;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorEnqueueService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorTaskService.Task;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.*;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmEmbeddingSettingEntity;
import com.scnu.interview_guide.modules.llmprovider.entity.LlmProviderEntity;
import com.scnu.interview_guide.modules.llmprovider.mapper.LlmEmbeddingSettingMapper;
import com.scnu.interview_guide.modules.llmprovider.mapper.LlmGlobalSettingMapper;
import com.scnu.interview_guide.modules.llmprovider.mapper.LlmProviderMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static com.scnu.interview_guide.common.ai.LlmProviderRegistry.GLOBAL_SETTINGS_ID;
import static com.scnu.interview_guide.common.ai.LlmProviderRegistry.VECTOR_DIMENSIONS;

@Service
public class LlmProviderConfigService {
    private static final String MASKED_KEY = "********";
    private final LlmProviderMapper providers;
    private final LlmGlobalSettingMapper settings;
    private final LlmEmbeddingSettingMapper embeddings;
    private final ApiKeyEncryptionService encryption;
    private final LlmProviderRegistry registry;
    private final EmbeddingAccess access;
    private final KnowledgeBaseVectorEnqueueService vectorQueue;
    private final TransactionTemplate transactions;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AiConfigProperties environment;
    private final ObjectProvider<EmbeddingConfigProperties> environmentEmbedding;
    private final boolean enabled;
    private final PythonAiClient pythonAi;
    private final PythonAiProperties pythonProperties;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public LlmProviderConfigService(LlmProviderMapper providers, LlmGlobalSettingMapper settings,
                                    LlmEmbeddingSettingMapper embeddings, ApiKeyEncryptionService encryption,
                                    LlmProviderRegistry registry, EmbeddingAccess access,
                                    KnowledgeBaseVectorEnqueueService vectorQueue, PlatformTransactionManager manager,
                                    JdbcTemplate jdbc, ObjectMapper json, AiConfigProperties environment,
                                    ObjectProvider<EmbeddingConfigProperties> environmentEmbedding,
                                    @Value("${app.ai.providers-enabled:true}") boolean enabled,
                                    PythonAiClient pythonAi, PythonAiProperties pythonProperties) {
        this.providers = providers;
        this.settings = settings;
        this.embeddings = embeddings;
        this.encryption = encryption;
        this.registry = registry;
        this.access = access;
        this.vectorQueue = vectorQueue;
        this.transactions = new TransactionTemplate(manager);
        this.jdbc = jdbc;
        this.json = json;
        this.environment = environment;
        this.environmentEmbedding = environmentEmbedding;
        this.enabled = enabled;
        this.pythonAi = pythonAi;
        this.pythonProperties = pythonProperties;
    }

    /** 独立导入已有环境配置，已保存的页面配置优先。 */
    @EventListener(ApplicationReadyEvent.class)
    public void seedEnvironment() {
        if (!enabled) return;
        write(() -> {
            var setting = settings.selectById(GLOBAL_SETTINGS_ID);
            if (setting.getDefaultChatProviderId() == null && environment.hasConnection()) {
                var request = new CreateRequest("environment-chat", environment.getBaseUrl(), environment.getApiKey(),
                        environment.getModel(), 0.2);
                if (providers.selectById(request.id()) == null) providers.insert(chatProvider(request));
                setting.setDefaultChatProviderId(request.id());
                settings.updateById(setting);
            }
            var embedding = environmentEmbedding.getIfAvailable();
            if (embedding != null && embeddings.selectById(GLOBAL_SETTINGS_ID) == null) {
                var request = new EmbeddingRequest(embedding.getBaseUrl(), embedding.getApiKey(), embedding.getModel());
                embeddings.insert(embeddingSetting(request, null));
            }
            return null;
        });
    }

    /** 返回文字模型和默认标记，API Key 仅显示掩码。 */
    public List<ProviderDTO> listProviders() {
        var defaultId = settings.selectById(GLOBAL_SETTINGS_ID).getDefaultChatProviderId();
        return providers.selectList(Wrappers.<LlmProviderEntity>lambdaQuery().orderByAsc(LlmProviderEntity::getId))
                .stream().map(provider -> dto(provider, defaultId)).toList();
    }

    /** 读取文字模型配置。 */
    public ProviderDTO getProvider(String id) {
        return dto(require(id), settings.selectById(GLOBAL_SETTINGS_ID).getDefaultChatProviderId());
    }

    /** 获取全平台默认文字模型编号。 */
    public DefaultProvider getDefaultProvider() {
        return new DefaultProvider(settings.selectById(GLOBAL_SETTINGS_ID).getDefaultChatProviderId());
    }

    /** 第一个文字模型自动成为平台默认。 */
    public void createProvider(CreateRequest request) {
        write(() -> {
            if (Set.of("list", "default-provider").contains(request.id())) throw bad("请使用其他供应商编号");
            if (providers.selectById(request.id()) != null) throw new BusinessException(ErrorCode.PROVIDER_ALREADY_EXISTS);
            providers.insert(chatProvider(request));
            var setting = settings.selectById(GLOBAL_SETTINGS_ID);
            if (setting.getDefaultChatProviderId() == null) {
                setting.setDefaultChatProviderId(request.id());
                settings.updateById(setting);
            }
            return null;
        });
    }

    /** 编辑文字模型，未填写的新密钥保留原加密值。 */
    public void updateProvider(String id, UpdateRequest request) {
        write(() -> {
            var provider = require(id);
            if (request.baseUrl() != null) provider.setBaseUrl(url(request.baseUrl()));
            if (request.model() != null) provider.setModel(required(request.model(), "文字模型"));
            if (request.temperature() != null) provider.setTemperature(temperature(request.temperature()));
            if (request.apiKey() != null) {
                var key = encryption.encrypt(required(request.apiKey(), "API Key"));
                provider.setApiKeyNonce(key.nonce());
                provider.setApiKeyCiphertext(key.ciphertext());
            }
            providers.updateById(provider);
            return null;
        });
    }

    /** 删除非默认文字模型。 */
    public void deleteProvider(String id) {
        write(() -> {
            require(id);
            if (id.equals(settings.selectById(GLOBAL_SETTINGS_ID).getDefaultChatProviderId())) {
                throw new BusinessException(ErrorCode.PROVIDER_DEFAULT_CANNOT_DELETE);
            }
            providers.deleteById(id);
            return null;
        });
    }

    /** 默认模型从下一次文字请求生效。 */
    public void updateDefaultProvider(DefaultProvider request) {
        write(() -> {
            var provider = require(required(request.defaultProvider(), "默认文字模型"));
            var setting = settings.selectById(GLOBAL_SETTINGS_ID);
            setting.setDefaultChatProviderId(provider.getId());
            settings.updateById(setting);
            return null;
        });
    }

    /** 读取全局向量模型的独立连接。 */
    public EmbeddingDTO getEmbedding() {
        var setting = embeddings.selectById(GLOBAL_SETTINGS_ID);
        return setting == null ? null : new EmbeddingDTO(setting.getBaseUrl(), MASKED_KEY, setting.getModel(), VECTOR_DIMENSIONS);
    }

    /** 更换向量空间时原子切换配置与索引，提交后再投递新任务。 */
    public void saveEmbedding(EmbeddingRequest request) {
        List<Task> tasks = access.write(() -> write(() -> {
            var before = embeddings.selectById(GLOBAL_SETTINGS_ID);
            var updated = embeddingSetting(request, before);
            if (before == null) embeddings.insert(updated);
            else embeddings.updateById(updated);
            if (before != null && before.getBaseUrl().equals(updated.getBaseUrl())
                    && before.getModel().equals(updated.getModel())) {
                return List.of();
            }
            return vectorQueue.prepareRebuild(invalidateVectors());
        }));
        vectorQueue.publishRebuild(tasks);
    }

    /** 重载客户端缓存。 */
    public void reloadProviders() { registry.reload(); }

    /** 使用独立的文字连接发送最小测试请求。 */
    public TestResult testProvider(String id) {
        var provider = require(id);
        if (pythonProperties.isModelTestEnabled()) {
            try {
                var result = pythonAi.testChatModel(chatConnection(provider));
                return new TestResult(result.success(), result.message(), result.model());
            } catch (BusinessException error) {
                return new TestResult(false, error.getMessage(), provider.getModel());
            } catch (IllegalStateException error) {
                return new TestResult(false, "AI 服务连接失败，请检查 Python 服务配置", provider.getModel());
            }
        }
        var payload = Map.of("model", provider.getModel(), "messages", List.of(Map.of("role", "user", "content", "Reply OK")),
                "stream", false, "max_tokens", 16);
        return test(provider.getBaseUrl(), "/chat/completions", provider.getModel(), provider.getApiKeyNonce(),
                provider.getApiKeyCiphertext(), payload,
                response -> !response.path("choices").path(0).path("message").path("content").asText().isBlank(),
                "文字模型连接成功", "接口响应缺少文字内容");
    }

    /** 按现有文字模型路由选择默认配置，保留环境变量的兜底行为。 */
    public ChatModelConnection defaultChatConnection() {
        var provider = enabled ? providers.findDefaultChat() : null;
        if (provider != null) return chatConnection(provider);
        if (environment.hasConnection()) {
            return new ChatModelConnection(environment.getBaseUrl(), environment.getModel(), environment.getApiKey(), 0.2);
        }
        throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND, "请由管理员配置平台默认文字模型");
    }

    private ChatModelConnection chatConnection(LlmProviderEntity provider) {
        return new ChatModelConnection(provider.getBaseUrl(), provider.getModel(),
                encryption.decrypt(provider.getApiKeyNonce(), provider.getApiKeyCiphertext()), provider.getTemperature());
    }

    /** 按当前全局配置选择知识库的向量模型。 */
    public EmbeddingModelConnection defaultEmbeddingConnection() {
        var setting = enabled ? embeddings.selectById(GLOBAL_SETTINGS_ID) : null;
        if (setting != null) {
            return new EmbeddingModelConnection(setting.getBaseUrl(), setting.getModel(),
                    encryption.decrypt(setting.getApiKeyNonce(), setting.getApiKeyCiphertext()), VECTOR_DIMENSIONS);
        }
        var config = environmentEmbedding.getIfAvailable();
        if (config != null) {
            return new EmbeddingModelConnection(config.getBaseUrl(), config.getModel(), config.getApiKey(), config.getDimensions());
        }
        throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND, "请由管理员配置全局向量模型");
    }

    /** 只测试保存的向量连接及其返回维度。 */
    public TestResult testEmbedding() {
        var setting = embeddings.selectById(GLOBAL_SETTINGS_ID);
        if (setting == null) throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND, "请先配置向量模型");
        var payload = Map.of("model", setting.getModel(), "input", List.of("HireU"), "dimensions", VECTOR_DIMENSIONS,
                "encoding_format", "float");
        return test(setting.getBaseUrl(), "/embeddings", setting.getModel(), setting.getApiKeyNonce(),
                setting.getApiKeyCiphertext(), payload,
                response -> {
                    var vector = response.path("data").path(0).path("embedding");
                    if (!vector.isArray() || vector.size() != VECTOR_DIMENSIONS) return false;
                    for (var element : vector) {
                        if (!element.isNumber() || !Float.isFinite(element.floatValue())) return false;
                    }
                    return true;
                }, "向量模型连接成功", "接口未返回有效的 1024 维向量");
    }

    /** 通过全局设置行串行化管理写入。 */
    private <T> T write(Supplier<T> action) {
        if (!enabled) throw bad("当前部署已关闭平台模型配置");
        return transactions.execute(status -> {
            settings.lockSettings();
            return action.get();
        });
    }

    /** 按文档顺序锁行，再清除旧向量，后台活动期间拒绝切换。 */
    private List<Long> invalidateVectors() {
        var ids = jdbc.queryForList("SELECT id FROM knowledge_bases ORDER BY id FOR UPDATE", Long.class);
        Integer busy = jdbc.queryForObject("""
                SELECT count(*) FROM knowledge_bases
                WHERE vector_status IN ('PENDING', 'PROCESSING') OR question_gen_status IN ('QUEUED', 'PROCESSING')
                """, Integer.class);
        if (busy != null && busy > 0) throw bad("请等待现有向量化和出题任务完成后再更换向量模型");
        jdbc.update("DELETE FROM vector_store");
        jdbc.update("""
                UPDATE knowledge_bases SET vector_status = 'NOT_INDEXED', chunk_count = 0, vector_error = NULL,
                    vector_attempt_id = NULL, vector_updated_at = CURRENT_TIMESTAMP, vector_recovery_count = 0
                """);
        return ids;
    }

    /** 连接结果仅返回状态和可操作提示。 */
    private TestResult test(String baseUrl, String path, String model, String nonce, String ciphertext,
                            Map<String, ?> payload, Predicate<JsonNode> valid, String success, String invalid) {
        try {
            var request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + encryption.decrypt(nonce, ciphertext))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new TestResult(false, "连接失败（HTTP " + response.statusCode() + "）", model);
            }
            return valid.test(json.readTree(response.body())) ? new TestResult(true, success, model)
                    : new TestResult(false, invalid, model);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return new TestResult(false, "连接测试被中断", model);
        } catch (Exception error) {
            return new TestResult(false, "连接失败，请检查地址、API Key 和模型权限", model);
        }
    }

    private LlmProviderEntity chatProvider(CreateRequest request) {
        var provider = new LlmProviderEntity();
        provider.setId(request.id());
        provider.setBaseUrl(url(request.baseUrl()));
        provider.setModel(required(request.model(), "文字模型"));
        provider.setTemperature(temperature(request.temperature() == null ? 0.2 : request.temperature()));
        var key = encryption.encrypt(required(request.apiKey(), "API Key"));
        provider.setApiKeyNonce(key.nonce());
        provider.setApiKeyCiphertext(key.ciphertext());
        return provider;
    }

    private LlmEmbeddingSettingEntity embeddingSetting(EmbeddingRequest request, LlmEmbeddingSettingEntity before) {
        var setting = new LlmEmbeddingSettingEntity();
        setting.setId(GLOBAL_SETTINGS_ID);
        setting.setBaseUrl(url(request.baseUrl()));
        setting.setModel(required(request.model(), "向量模型"));
        if (before != null && !StringUtils.hasText(request.apiKey())) {
            setting.setApiKeyNonce(before.getApiKeyNonce());
            setting.setApiKeyCiphertext(before.getApiKeyCiphertext());
        } else {
            var key = encryption.encrypt(required(request.apiKey(), "API Key"));
            setting.setApiKeyNonce(key.nonce());
            setting.setApiKeyCiphertext(key.ciphertext());
        }
        return setting;
    }

    private String url(String value) {
        String normalized = required(value, "Base URL").replaceAll("/+$", "");
        try {
            var uri = URI.create(normalized);
            if (uri.getScheme() != null && Set.of("http", "https").contains(uri.getScheme())
                    && uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null) {
                return normalized;
            }
        } catch (IllegalArgumentException error) {
            throw bad("Base URL 不合法");
        }
        throw bad("Base URL 须使用 HTTP 或 HTTPS 地址，且仅填写接口根路径");
    }

    private double temperature(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 2) throw bad("温度必须在 0～2 之间");
        return value;
    }

    private LlmProviderEntity require(String id) {
        var provider = providers.selectById(id);
        if (provider == null) throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND);
        return provider;
    }

    private ProviderDTO dto(LlmProviderEntity provider, String defaultId) {
        return new ProviderDTO(provider.getId(), provider.getBaseUrl(), MASKED_KEY, provider.getModel(),
                provider.getTemperature(), provider.getId().equals(defaultId));
    }

    private static String required(String value, String name) {
        if (!StringUtils.hasText(value)) throw bad("请填写" + name);
        return value.trim();
    }

    private static BusinessException bad(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST, message);
    }
}
