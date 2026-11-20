package com.scnu.interview_guide.modules.llmprovider.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("llm_embedding_settings")
public class LlmEmbeddingSettingEntity {
    @TableId(type = IdType.INPUT)
    private Integer id;
    private String baseUrl;
    private String apiKeyNonce;
    private String apiKeyCiphertext;
    private String model;
}
