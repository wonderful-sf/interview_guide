package com.scnu.interview_guide.modules.hireucommunication.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hireu_messages")
public class HireUMessageEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long conversationId;
    private Long senderAccountId;
    private String messageType;
    private String content;
    private LocalDateTime createdAt;
}
