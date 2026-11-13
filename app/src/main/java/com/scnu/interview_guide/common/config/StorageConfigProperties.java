package com.scnu.interview_guide.common.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * S3 兼容对象存储配置，供 MinIO 或 RustFS 使用
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.storage")
public class StorageConfigProperties {

    private String endpoint;

    private String accessKey;

    private String secretKey;

    private String bucket;

    private String region = "us-east-1";

    private Duration apiCallTimeout = Duration.ofSeconds(60);

    private Duration apiCallAttemptTimeout = Duration.ofSeconds(20);

    private boolean autoCreateBucket = true;
}
