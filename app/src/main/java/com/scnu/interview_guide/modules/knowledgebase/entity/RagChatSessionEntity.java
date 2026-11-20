package com.scnu.interview_guide.modules.knowledgebase.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("rag_chat_sessions")
public class RagChatSessionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long accountId;
    private String title;
    private Integer messageCount;
    private Boolean isPinned;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
