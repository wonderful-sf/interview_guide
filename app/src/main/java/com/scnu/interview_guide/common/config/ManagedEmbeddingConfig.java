package com.scnu.interview_guide.common.config;

import com.scnu.interview_guide.common.ai.LlmProviderRegistry;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/** 页面配置可独立启用向量模型，环境模型用于兼容已有部署。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.ai", name = "providers-enabled", havingValue = "true")
public class ManagedEmbeddingConfig {

    /** 知识库注入全局路由，保存页面配置后生效。 */
    @Bean
    @Primary
    EmbeddingModel managedEmbeddingModel(LlmProviderRegistry registry,
                                         @Qualifier("embeddingModel") ObjectProvider<EmbeddingModel> environment) {
        return registry.routingEmbeddingModel(environment::getIfAvailable);
    }
}
