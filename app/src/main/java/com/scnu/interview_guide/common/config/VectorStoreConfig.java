package com.scnu.interview_guide.common.config;

import com.scnu.interview_guide.common.ai.LlmProviderRegistry;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.Assert;

/** 使用 Flyway 管理的向量表，不让 Spring AI 自动建表或探测模型维度。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("${app.ai.providers-enabled:false} || ${app.embedding.enabled:false}")
public class VectorStoreConfig {

    /** 创建与 V8 表结构一致的 PgVectorStore；Flyway 迁移完成后才检查表结构。 */
    @Bean
    @DependsOnDatabaseInitialization
    public PgVectorStore vectorStore(JdbcTemplate jdbc, EmbeddingModel embeddingModel,
                                     ObjectProvider<EmbeddingConfigProperties> environment) {
        var properties = environment.getIfAvailable();
        Assert.isTrue(properties == null || properties.getDimensions() == LlmProviderRegistry.VECTOR_DIMENSIONS,
                "当前向量表为1024维；更换维度需要先制定数据库迁移与重新向量化方案");
        return PgVectorStore.builder(jdbc, embeddingModel)
                .dimensions(LlmProviderRegistry.VECTOR_DIMENSIONS)
                .distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW)
                .initializeSchema(false)
                .vectorTableValidationsEnabled(true)
                .build();
    }
}
