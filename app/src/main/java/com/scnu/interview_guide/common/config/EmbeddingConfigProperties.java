package com.scnu.interview_guide.common.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 独立于聊天模型的向量模型配置。
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app.embedding")
public class EmbeddingConfigProperties {

    @NotBlank
    private String baseUrl;

    @NotBlank
    private String apiKey;

    @NotBlank
    private String model;

    @Min(1)
    private int dimensions = 1024;
}
