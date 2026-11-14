package com.scnu.interview_guide.common.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/** 显式开启才调用真实模型；只发送合成短文本，不读取用户文档。 */
class EmbeddingConnectionIntegrationTests {

    @Test
    @EnabledIfSystemProperty(named = "embedding.integration", matches = "true")
    void configuredModelReturnsExpectedDimensions() {
        SpringApplication application = new SpringApplication(TestConfig.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        Path repository = Path.of(System.getProperty("user.dir")).getParent();
        try (var context = application.run("--springdotenv.directory=" + repository,
                "--app.embedding.enabled=true")) {
            int dimensions = context.getBean(EmbeddingConfigProperties.class).getDimensions();
            float[] vector;
            try {
                vector = context.getBean(EmbeddingModel.class).embed("Java事务保证数据一致性。");
            } catch (RuntimeException error) {
                // 上游异常消息可能包含地址或响应正文，不写入测试报告。
                fail("Embedding 连通性测试失败，异常类型: " + error.getClass().getSimpleName());
                return;
            }
            assertThat(vector.length).isEqualTo(dimensions);
            boolean nonZero = false;
            for (float value : vector) {
                assertThat(Float.isFinite(value)).isTrue();
                nonZero |= value != 0;
            }
            assertThat(nonZero).isTrue();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(EmbeddingConfig.class)
    static class TestConfig { }
}
