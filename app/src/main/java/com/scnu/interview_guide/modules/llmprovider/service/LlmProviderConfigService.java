package com.scnu.interview_guide.modules.llmprovider.service;

import com.scnu.interview_guide.common.ai.*;
import com.scnu.interview_guide.common.config.*;
import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.*;
import com.scnu.interview_guide.modules.llmprovider.entity.*;
import com.scnu.interview_guide.modules.llmprovider.mapper.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;
import tools.jackson.databind.ObjectMapper;

/** 管理API只返回掩码；锁内短事务保存，连通性测试在事务外执行。 */
@Service
public class LlmProviderConfigService {
    private final LlmProviderMapper providers;
    private final LlmGlobalSettingMapper settings;
    private final ApiKeyEncryptionService encryption;
    private final LlmProviderRegistry registry;
    private final EmbeddingAccess access;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AiConfigProperties environment;
    private final ObjectProvider<EmbeddingConfigProperties> environmentEmbedding;
    private final boolean enabled;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public LlmProviderConfigService(LlmProviderMapper providers,LlmGlobalSettingMapper settings,ApiKeyEncryptionService encryption,
            LlmProviderRegistry registry,EmbeddingAccess access,org.springframework.transaction.PlatformTransactionManager manager,
            JdbcTemplate jdbc,ObjectMapper json,AiConfigProperties environment,ObjectProvider<EmbeddingConfigProperties> environmentEmbedding,
            @Value("${app.ai.providers-enabled:true}") boolean enabled) {
        this.providers=providers;this.settings=settings;this.encryption=encryption;this.registry=registry;this.access=access;
        this.tx=new TransactionTemplate(manager);this.jdbc=jdbc;this.json=json;this.environment=environment;
        this.environmentEmbedding=environmentEmbedding;this.enabled=enabled;
    }

    /** 首次启动导入已有环境配置，以后以数据库为准，不覆盖页面修改。 */
    @EventListener(ApplicationReadyEvent.class)
    public void seedEnvironment() {
        if(!enabled) return;
        write(() -> {
            var setting=settings.lockSettings();
            if(providers.selectCount(null)>0) return null;
            var chat=entity("environment-chat",environment.getBaseUrl(),environment.getApiKey(),environment.getModel(),null,null,false,0.2);
            providers.insert(chat);setting.setDefaultChatProviderId(chat.getId());
            var embedding=environmentEmbedding.getIfAvailable();
            if(embedding!=null) {
                var vector=entity("environment-embedding",embedding.getBaseUrl(),embedding.getApiKey(),environment.getModel(),
                        embedding.getModel(),embedding.getDimensions(),true,0.2);
                providers.insert(vector);setting.setDefaultEmbeddingProviderId(vector.getId());
            }
            settings.updateById(setting);return null;
        });
    }

    /** 读取密钥掩码及各自的默认标志。 */
    public List<ProviderDTO> listProviders() { var s=settings.selectById(1);return providers.selectList(null).stream().sorted(Comparator.comparing(LlmProviderEntity::getId)).map(p -> dto(p,s)).toList(); }
    /** 查询单项，找不到返回11001。 */
    public ProviderDTO getProvider(String id) { return dto(require(id),settings.selectById(1)); }
    /** 返回聊天与向量两个独立默认编号。 */
    public DefaultProvider getDefaultProvider() { var s=settings.selectById(1);return new DefaultProvider(s.getDefaultChatProviderId(),s.getDefaultEmbeddingProviderId()); }

    /** 新增供应商，名称唯一；保存时不联网。 */
    public void createProvider(CreateRequest r) {
        write(() -> {
            if(providers.selectById(r.id())!=null) throw new BusinessException(ErrorCode.PROVIDER_ALREADY_EXISTS);
            providers.insert(entity(r.id(),r.baseUrl(),r.apiKey(),r.model(),r.embeddingModel(),r.embeddingDimensions(),r.supportsEmbedding(),r.temperature()));
            return null;
        });
    }

    /** null保留旧字段；空Embedding模型可以清除，API Key空白不能覆盖旧密钥。 */
    public void updateProvider(String id,UpdateRequest r) {
        write(() -> {
            var before=require(id);var setting=settings.selectById(1);
            var updated=entity(id,r.baseUrl()==null ? before.getBaseUrl():r.baseUrl(),r.apiKey()==null ? encryption.decrypt(before.getApiKeyNonce(),before.getApiKeyCiphertext()):r.apiKey(),
                    r.model()==null ? before.getModel():r.model(),r.embeddingModel()==null ? before.getEmbeddingModel():r.embeddingModel(),
                    r.embeddingDimensions()==null ? before.getEmbeddingDimensions():r.embeddingDimensions(),r.supportsEmbedding()==null ? before.getSupportsEmbedding():r.supportsEmbedding(),
                    r.temperature()==null ? before.getTemperature():r.temperature());
            if(id.equals(setting.getDefaultEmbeddingProviderId())) {
                requireEmbedding(updated);
                if(!Objects.equals(before.getBaseUrl(),updated.getBaseUrl()) || !Objects.equals(before.getEmbeddingModel(),updated.getEmbeddingModel())) invalidateVectors();
            }
            // MyBatis默认忽略null：清空可选模型字段需要显式SQL，防止“保存成功”但仍保留旧值。
            jdbc.update("UPDATE llm_providers SET base_url=?,api_key_nonce=?,api_key_ciphertext=?,model=?,embedding_model=?,embedding_dimensions=?,supports_embedding=?,temperature=? WHERE id=?",
                    updated.getBaseUrl(),updated.getApiKeyNonce(),updated.getApiKeyCiphertext(),updated.getModel(),updated.getEmbeddingModel(),updated.getEmbeddingDimensions(),updated.getSupportsEmbedding(),updated.getTemperature(),id);
            return null;
        });
    }

    /** 默认供应商不能删除，必须先切换到其他供应商。 */
    public void deleteProvider(String id) {
        write(() -> { require(id);var s=settings.selectById(1);
            if(id.equals(s.getDefaultChatProviderId()) || id.equals(s.getDefaultEmbeddingProviderId())) throw new BusinessException(ErrorCode.PROVIDER_DEFAULT_CANNOT_DELETE);
            providers.deleteById(id);return null;
        });
    }

    /** 聊天默认从下一次请求生效，运行中的请求继续使用原配置。 */
    public void updateDefaultProvider(DefaultProvider r) { write(() -> {var p=require(required(r.defaultProvider(),"默认文字服务"));var s=settings.selectById(1);s.setDefaultChatProviderId(p.getId());settings.updateById(s);return null;}); }

    /** 切换Embedding使已有向量失效，文档保留并需手动重新向量化。 */
    public void updateDefaultEmbeddingProvider(DefaultProvider r) {
        write(() -> {var p=require(required(r.defaultEmbeddingProvider(),"默认向量服务"));requireEmbedding(p);var s=settings.selectById(1);
            if(!p.getId().equals(s.getDefaultEmbeddingProviderId())) { invalidateVectors();s.setDefaultEmbeddingProviderId(p.getId());settings.updateById(s); }
            return null;
        });
    }

    /** 重载只清理客户端查找缓存，不重复导入环境变量。 */
    public void reloadProviders() { registry.reload(); }

    /** 发起一次短聊天验证认证与模型，不输出上游响应正文或密钥。 */
    public TestResult testProvider(String id) {
        var p=require(id);
        try {
            String body=json.writeValueAsString(Map.of("model",p.getModel(),"messages",List.of(Map.of("role","user","content","Reply OK")),"stream",false,"max_tokens",16));
            var request=HttpRequest.newBuilder(URI.create(p.getBaseUrl().replaceAll("/+$","")+"/chat/completions"))
                    .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+encryption.decrypt(p.getApiKeyNonce(),p.getApiKeyCiphertext()))
                    .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()<200 || response.statusCode()>=300) return new TestResult(false,"连接失败：HTTP "+response.statusCode(),p.getModel());
            var content=json.readTree(response.body()).path("choices").path(0).path("message").path("content").asText();
            return new TestResult(!content.isBlank(),content.isBlank()?"接口响应缺少聊天内容":"聊天连接成功；尚未验证Embedding能力",p.getModel());
        } catch(InterruptedException e) { Thread.currentThread().interrupt();return new TestResult(false,"连接测试被中断",p.getModel()); }
        catch(Exception e) { return new TestResult(false,"连接失败，请检查地址、网络、API Key和模型权限",p.getModel()); }
    }

    /** 写锁覆盖事务提交，避免模型切换后旧向量才提交；同一事务锁全局设置行。 */
    private <T> T write(Supplier<T> action) {
        return access.write(() -> {var result=tx.execute(status -> {settings.lockSettings();return action.get();});registry.reload();return result;});
    }
    /** 有排队/运行任务时拒绝切换，避免后台恢复继续使用旧空间；已完成向量清理在事务内。 */
    private void invalidateVectors() {
        Integer busy=jdbc.queryForObject("SELECT count(*) FROM knowledge_bases WHERE vector_status IN ('PENDING','PROCESSING') OR question_gen_status IN ('QUEUED','PROCESSING')",Integer.class);
        if(busy!=null && busy>0) throw bad("存在向量化或出题任务，请等待完成后切换向量模型");
        jdbc.update("DELETE FROM vector_store");
        jdbc.update("UPDATE knowledge_bases SET vector_status='NOT_INDEXED',chunk_count=0,vector_error=NULL,vector_attempt_id=NULL,vector_updated_at=CURRENT_TIMESTAMP WHERE vector_status='COMPLETED'");
    }
    /** 验证并规范化兼容接口地址，禁止URL中包含凭据、查询或片段。 */
    private String url(String value) {
        String result=required(value,"Base URL").replaceAll("/+$","");
        try {var uri=URI.create(result);if(!Set.of("http","https").contains(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null) throw bad("Base URL必须为不含凭据和查询参数的HTTP地址");}
        catch(IllegalArgumentException e) {throw bad("Base URL不合法");}
        return result;
    }
    /** 字段验证集中在保存前，防止无效默认模型进入运行时。 */
    private LlmProviderEntity entity(String id,String base,String secret,String model,String embedding,Integer dimensions,Boolean supports,Double temperature) {
        var p=new LlmProviderEntity();p.setId(id);p.setBaseUrl(url(base));p.setModel(required(model,"聊天模型"));
        p.setEmbeddingModel(embedding==null || embedding.isBlank() ? null:embedding.trim());p.setSupportsEmbedding(Boolean.TRUE.equals(supports));
        p.setEmbeddingDimensions(dimensions==null ? 1024:dimensions);p.setTemperature(temperature==null ? 0.2:temperature);
        if(!Double.isFinite(p.getTemperature()) || p.getTemperature()<0 || p.getTemperature()>2) throw bad("温度必须在0～2之间");
        if(Boolean.TRUE.equals(p.getSupportsEmbedding())) requireEmbedding(p);
        var encrypted=encryption.encrypt(required(secret,"API Key"));p.setApiKeyNonce(encrypted.nonce());p.setApiKeyCiphertext(encrypted.ciphertext());return p;
    }
    private void requireEmbedding(LlmProviderEntity p) { if(!Boolean.TRUE.equals(p.getSupportsEmbedding()) || p.getEmbeddingModel()==null || !Integer.valueOf(1024).equals(p.getEmbeddingDimensions())) throw bad("当前知识库只接受1024维Embedding模型"); }
    private LlmProviderEntity require(String id) {var p=providers.selectById(id);if(p==null) throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND);return p;}
    private ProviderDTO dto(LlmProviderEntity p,LlmGlobalSettingEntity s) {return new ProviderDTO(p.getId(),p.getBaseUrl(),"********",p.getModel(),p.getEmbeddingModel(),p.getEmbeddingDimensions(),Boolean.TRUE.equals(p.getSupportsEmbedding()),p.getTemperature(),p.getId().equals(s.getDefaultChatProviderId()),p.getId().equals(s.getDefaultEmbeddingProviderId()));}
    private static String required(String value,String name) {if(value==null || value.isBlank()) throw bad(name+"不能为空");return value.trim();}
    private static BusinessException bad(String message) {return new BusinessException(ErrorCode.BAD_REQUEST,message);}
}
