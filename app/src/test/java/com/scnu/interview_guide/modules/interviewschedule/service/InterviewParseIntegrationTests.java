package com.scnu.interview_guide.modules.interviewschedule.service;

import com.scnu.interview_guide.common.ai.PromptSanitizer;
import com.scnu.interview_guide.common.config.AiConfigProperties;
import com.scnu.interview_guide.infrastructure.ai.ChatModelConnection;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.PythonAiProperties;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InterviewParseIntegrationTests {

    @Test
    @EnabledIfSystemProperty(named = "schedule.ai.integration", matches = "true")
    void parseSyntheticInvitationWithConfiguredModel() {
        SpringApplication application = new SpringApplication(TestConfig.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        Path repository = Path.of(System.getProperty("user.dir")).getParent();
        try (var context = application.run("--springdotenv.directory=" + repository,
                "--app.ai.max-retries=0", "--app.ai.read-timeout=45s")) {
            // 仅发送合成邀约，不包含用户真实面试信息。
            var result = context.getBean(InterviewParseService.class).parse(
                    "你好，我们是日程解析测试公司，邀请你应聘Java开发工程师，"
                            + "面试定于2026年12月1日下午2点，通过视频进行第二轮面试，预计30分钟。");
            assertThat(result.getSuccess()).isTrue();
            assertThat(result.getParseMethod()).isEqualTo("ai");
            assertThat(result.getData().getCompanyName()).isEqualTo("日程解析测试公司");
            assertThat(result.getData().getPosition()).isEqualTo("Java开发工程师");
            assertThat(result.getData().getInterviewTime()).hasToString("2026-12-01T14:00");
            assertThat(result.getData().getInterviewType()).isEqualTo("VIDEO");
            assertThat(result.getData().getRoundNumber()).isEqualTo(2);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AiConfigProperties.class, PythonAiProperties.class})
    @Import({PythonAiClient.class, PromptSanitizer.class, InterviewParseService.class})
    static class TestConfig {
        @Bean
        LlmProviderConfigService providers(AiConfigProperties config) {
            var providers = mock(LlmProviderConfigService.class);
            when(providers.defaultChatConnection()).thenReturn(new ChatModelConnection(
                    config.getBaseUrl(), config.getModel(), config.getApiKey(), 0.2));
            return providers;
        }
    }
}
