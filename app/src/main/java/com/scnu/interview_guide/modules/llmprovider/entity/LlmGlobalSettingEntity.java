package com.scnu.interview_guide.modules.llmprovider.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

@Data
@TableName("llm_global_settings")
public class LlmGlobalSettingEntity {
    @TableId(type=IdType.INPUT) private Integer id;
    private String defaultChatProviderId;
    private String defaultEmbeddingProviderId;
}
