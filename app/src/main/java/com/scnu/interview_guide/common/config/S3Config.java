package com.scnu.interview_guide.common.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;

/**
 * S3 客户端配置，用于连接 MinIO 等 S3 兼容对象存储
 */
@Configuration
@RequiredArgsConstructor
public class S3Config {

    private final StorageConfigProperties storageConfig;

    /**
     * 使用配置的地址、区域和凭据创建客户端，由 Spring 在关闭时释放资源
     */
    @Bean
    public S3Client s3Client() {
        AwsBasicCredentials credentials = AwsBasicCredentials.create(
                storageConfig.getAccessKey(),
                storageConfig.getSecretKey());

        return S3Client.builder()
                .endpointOverride(URI.create(storageConfig.getEndpoint()))
                .region(Region.of(storageConfig.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(credentials))
                .overrideConfiguration(clientOverrideConfiguration())
                .httpClientBuilder(ApacheHttpClient.builder()
                        .connectionTimeout(storageConfig.getApiCallAttemptTimeout())
                        .connectionAcquisitionTimeout(storageConfig.getApiCallAttemptTimeout())
                        .socketTimeout(storageConfig.getApiCallAttemptTimeout()))
                // 使用 endpoint/bucket 路径，避免 bucket.localhost 的 DNS 解析问题。
                .forcePathStyle(true)
                .build();
    }

    /**
     * 设置单次尝试和整个 API 调用的超时时间
     */
    private ClientOverrideConfiguration clientOverrideConfiguration() {
        ClientOverrideConfiguration.Builder builder = ClientOverrideConfiguration.builder();
        if (storageConfig.getApiCallTimeout() != null) {
            builder.apiCallTimeout(storageConfig.getApiCallTimeout());
        }
        if (storageConfig.getApiCallAttemptTimeout() != null) {
            builder.apiCallAttemptTimeout(storageConfig.getApiCallAttemptTimeout());
        }
        return builder.build();
    }
}
