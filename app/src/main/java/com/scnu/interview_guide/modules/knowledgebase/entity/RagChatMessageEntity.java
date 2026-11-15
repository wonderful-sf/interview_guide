package com.scnu.interview_guide.modules.knowledgebase.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("rag_chat_messages")
public class RagChatMessageEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sessionId;
    private String type;
    private String content;
    private Integer messageOrder;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
