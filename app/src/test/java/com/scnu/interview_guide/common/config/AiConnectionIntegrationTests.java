package com.scnu.interview_guide.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

class AiConnectionIntegrationTests {

    @Test
    @DisplayName("从根 .env 读取专属地址、密钥及模型，实际发起一次简短模型调用")
    @EnabledIfSystemProperty(named = "ai.integration", matches = "true")
    void callConfiguredModel() {
        SpringApplication application = new SpringApplication(TestConfig.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        Path repository = Path.of(System.getProperty("user.dir")).getParent();
        try (var context = application.run("--springdotenv.directory=" + repository,
                "--app.ai.max-retries=0", "--app.ai.read-timeout=30s")) {
            String reply;
            try {
                reply = context.getBean(ChatClient.class).prompt()
                        .user("这是一条接口连通性测试，请只回复 OK，不要解释。")
                        .options(OpenAiChatOptions.builder().maxTokens(128))
                        .call().content();
            } catch (RuntimeException error) {
                // 不把上游错误正文或凭据带入测试报告。
                fail("AI 连通性测试失败，异常类型: " + error.getClass().getSimpleName());
                return;
            }
            assertThat(reply != null && !reply.isBlank()).isTrue();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiConfigProperties.class)
    @Import(AiConfig.class)
    static class TestConfig {
    }
}
