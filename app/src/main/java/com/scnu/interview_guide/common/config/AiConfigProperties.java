package com.scnu.interview_guide.common.config;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 单个 AI 模型服务的连接配置
 */
@Getter
@Setter
@Validated
@Component
@ConfigurationProperties(prefix = "app.ai")
public class AiConfigProperties {

    @NotBlank
    private String baseUrl;

    @NotBlank
    private String apiKey;

    @NotBlank
    private String model;

    private Duration connectTimeout = Duration.ofSeconds(10);

    private Duration readTimeout = Duration.ofSeconds(180);

    private Duration writeTimeout = Duration.ofSeconds(30);

    private Duration requestTimeout = Duration.ofSeconds(180);

    // 简历消费者负责有界重试，避免 SDK 内部重试叠加单次等待时间。
    private int maxRetries = 0;
}
