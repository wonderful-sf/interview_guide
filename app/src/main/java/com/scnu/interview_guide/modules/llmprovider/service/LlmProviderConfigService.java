package com.scnu.interview_guide.modules.llmprovider.service;

import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorEnqueueService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorTaskService.Task;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorizationProperties;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class LlmProviderConfigService {
    private final PythonAiClient pythonAi;
    private final EmbeddingAccess access;
    private final KnowledgeBaseVectorEnqueueService vectorQueue;
    private final KnowledgeBaseVectorizationProperties vectorization;

    /** Java 完成 Flyway 后请求 Python 导入首次部署的环境配置。 */
    @EventListener(ApplicationReadyEvent.class)
    public void seedEnvironment() {
        try {
            pythonAi.providerRequest(HttpMethod.POST, "/seed", null, Void.class);
        } catch (BusinessException error) {
            log.warn("Python AI 初始化模型配置失败: code={}", error.getErrorCode().getCode());
        }
    }

    /** 返回文字模型和默认标记，界面只收到掩码。 */
    public List<ProviderDTO> listProviders() {
        return pythonAi.providerRequest(HttpMethod.GET, "/chat", null, ProviderList.class).providers();
    }

    /** 查询指定文字模型。 */
    public ProviderDTO getProvider(String id) {
        return pythonAi.providerRequest(HttpMethod.GET, chatPath(id), null, ProviderDTO.class);
    }

    /** 获取全局默认文字模型。 */
    public DefaultProvider getDefaultProvider() {
        return pythonAi.providerRequest(HttpMethod.GET, "/default-chat", null, DefaultProvider.class);
    }

    /** 将管理员提供的文字模型配置交给 Python 保存。 */
    public void createProvider(CreateRequest request) {
        pythonAi.providerRequest(HttpMethod.POST, "/chat", request, Void.class);
    }

    /** 更新文字模型，可保留已保存的凭据。 */
    public void updateProvider(String id, UpdateRequest request) {
        pythonAi.providerRequest(HttpMethod.PUT, chatPath(id), request, Void.class);
    }

    /** 删除未设为默认的文字模型。 */
    public void deleteProvider(String id) {
        pythonAi.providerRequest(HttpMethod.DELETE, chatPath(id), null, Void.class);
    }

    /** 切换后，后续 AI 请求使用新的默认模型。 */
    public void updateDefaultProvider(DefaultProvider request) {
        pythonAi.providerRequest(HttpMethod.PUT, "/default-chat", request, Void.class);
    }

    /** 读取可选快速与备用模型角色。 */
    public RoutingSettings getRoutingSettings() {
        return pythonAi.providerRequest(HttpMethod.GET, "/routing", null, RoutingSettings.class);
    }

    /** 保存可选快速与备用模型角色。 */
    public void saveRoutingSettings(RoutingSettings settings) {
        pythonAi.providerRequest(HttpMethod.PUT, "/routing", settings, Void.class);
    }

    /** 查询独立的全局向量模型配置。 */
    public EmbeddingDTO getEmbedding() {
        return pythonAi.providerRequest(HttpMethod.GET, "/embedding", null, EmbeddingConfig.class).config();
    }

    /** Python 提交向量配置与待重建任务后，Java 再投递消息。 */
    public void saveEmbedding(EmbeddingRequest request) {
        var payload = new SaveEmbedding(request.baseUrl(), request.apiKey(), request.model(), vectorization.isEnabled());
        var result = access.write(() -> pythonAi.providerRequest(HttpMethod.PUT, "/embedding", payload, RebuildTasks.class));
        vectorQueue.publishRebuild(result.tasks());
    }

    /** 测试管理员选中的文字模型。 */
    public TestResult testProvider(String id) {
        return pythonAi.probeProvider(chatPath(id) + "/test", TestResult.class);
    }

    /** 测试已保存的全局向量模型及返回维度。 */
    public TestResult testEmbedding() {
        return pythonAi.probeProvider("/embedding/test", TestResult.class);
    }

    private String chatPath(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(ErrorCode.PROVIDER_NOT_FOUND);
        }
        return "/chat/" + id;
    }

    private record ProviderList(List<ProviderDTO> providers) {}
    private record EmbeddingConfig(EmbeddingDTO config) {}
    private record SaveEmbedding(String baseUrl, String apiKey, String model, boolean rebuild) {
        @Override
        public String toString() {
            return "SaveEmbedding[redacted]";
        }
    }
    private record RebuildTasks(List<Task> tasks) {}
}
