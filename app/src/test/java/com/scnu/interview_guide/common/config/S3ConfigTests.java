package com.scnu.interview_guide.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.support.ResourcePropertySource;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class S3ConfigTests {

    @Test
    @DisplayName("使用环境变量凭据创建实际 S3 客户端，并签名访问 MinIO 存储桶")
    @EnabledIfEnvironmentVariable(named = "APP_STORAGE_ACCESS_KEY", matches = ".+")
    void connectToConfiguredBucket() {
        new ApplicationContextRunner()
                .withUserConfiguration(TestConfig.class, S3Config.class)
                .withInitializer(context -> {
                    try {
                        context.getEnvironment().getPropertySources().addLast(
                                new ResourcePropertySource("classpath:application.properties"));
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    S3Client client = context.getBean(S3Client.class);
                    StorageConfigProperties properties = context.getBean(StorageConfigProperties.class);
                    assertThat(client.headBucket(HeadBucketRequest.builder()
                            .bucket(properties.getBucket()).build()).sdkHttpResponse().isSuccessful()).isTrue();
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageConfigProperties.class)
    static class TestConfig {
    }
}
