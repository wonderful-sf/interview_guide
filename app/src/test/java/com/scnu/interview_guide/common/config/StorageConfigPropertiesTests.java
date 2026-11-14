package com.scnu.interview_guide.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.ResourcePropertySource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class StorageConfigPropertiesTests {

    @Test
    @DisplayName("实际配置文件的环境变量占位符可绑定存储地址、凭据、超时及建桶开关")
    void bindStoragePropertiesFromApplicationConfiguration() {
        new ApplicationContextRunner()
                .withUserConfiguration(TestConfig.class)
                .withInitializer(context -> {
                    // 此测试验证指定占位符，避免本机真实存储环境变量参与宽松绑定。
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    try {
                        context.getEnvironment().getPropertySources().addLast(
                                new ResourcePropertySource("classpath:application.properties"));
                    } catch (java.io.IOException e) {
                        throw new IllegalStateException(e);
                    }
                })
                .withPropertyValues(
                        "APP_STORAGE_ENDPOINT=http://127.0.0.1:19000",
                        "APP_STORAGE_ACCESS_KEY=test-access",
                        "APP_STORAGE_SECRET_KEY=test-secret",
                        "APP_STORAGE_BUCKET=test-resumes",
                        "APP_STORAGE_REGION=test-region",
                        "APP_STORAGE_API_CALL_TIMEOUT=45s",
                        "APP_STORAGE_API_CALL_ATTEMPT_TIMEOUT=12s",
                        "APP_STORAGE_AUTO_CREATE_BUCKET=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    StorageConfigProperties properties = context.getBean(StorageConfigProperties.class);
                    assertThat(properties.getEndpoint()).isEqualTo("http://127.0.0.1:19000");
                    assertThat(properties.getAccessKey()).isEqualTo("test-access");
                    assertThat(properties.getSecretKey()).isEqualTo("test-secret");
                    assertThat(properties.getBucket()).isEqualTo("test-resumes");
                    assertThat(properties.getRegion()).isEqualTo("test-region");
                    assertThat(properties.getApiCallTimeout()).isEqualTo(Duration.ofSeconds(45));
                    assertThat(properties.getApiCallAttemptTimeout()).isEqualTo(Duration.ofSeconds(12));
                    assertThat(properties.isAutoCreateBucket()).isFalse();
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageConfigProperties.class)
    static class TestConfig {
    }
}
