package com.scnu.interview_guide.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DotenvIntegrationTests {

    @TempDir
    Path directory;

    @Test
    @DisplayName("Spring Boot 自动读取 .env 并绑定存储配置")
    void loadDotenv() throws Exception {
        verifyStorageKey(Map.of(), "dotenv-test-access");
    }

    @Test
    @DisplayName("真实环境变量优先于 .env 中的同名配置")
    void environmentOverridesDotenv() throws Exception {
        verifyStorageKey(Map.of("APP_STORAGE_ACCESS_KEY", "environment-test-access"),
                "environment-test-access");
    }

    private void verifyStorageKey(Map<String, Object> environmentVariables, String expectedKey) throws Exception {
        Files.writeString(directory.resolve(".env"), "APP_STORAGE_ACCESS_KEY=dotenv-test-access\n");
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        environmentVariables));
        SpringApplication application = new SpringApplication(TestConfig.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setEnvironment(environment);
        try (var context = application.run("--springdotenv.directory=" + directory,
                "--springdotenv.ignore-if-missing=false")) {
            StorageConfigProperties properties = context.getBean(StorageConfigProperties.class);
            // 只比较结果，失败时也不打印配置值。
            assertThat(expectedKey.equals(properties.getAccessKey())).isTrue();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageConfigProperties.class)
    static class TestConfig {
    }
}
