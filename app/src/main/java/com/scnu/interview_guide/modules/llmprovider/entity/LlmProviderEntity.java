package com.scnu.interview_guide.modules.llmprovider.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

/** 数据库仅保存加密密钥，不直接作为API返回。 */
@Data
@TableName("llm_providers")
public class LlmProviderEntity {
    @TableId(type=IdType.INPUT) private String id;
    private String baseUrl;
    private String apiKeyNonce;
    private String apiKeyCiphertext;
    private String model;
    private String embeddingModel;
    private Integer embeddingDimensions;
    private Boolean supportsEmbedding;
    private Double temperature;
}
