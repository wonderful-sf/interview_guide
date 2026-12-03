package com.scnu.interview_guide.modules.assistant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("assistant_sessions")
public class AssistantSessionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long accountId;
    private String title;
    private Integer turnCount;
    private String pendingInterruptJson;
    private LocalDateTime updatedAt;
}
