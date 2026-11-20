package com.scnu.interview_guide.modules.hireucommunication.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.scnu.interview_guide.modules.hireujob.mapper.JsonbStringTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName(value = "hireu_conversations", autoResultMap = true)
public class HireUConversationEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long candidateAccountId;
    private Long hrAccountId;
    private Long jobId;
    private String status;
    private Long declinedBy;
    private String contactStatus;
    private Long contactRequestedBy;
    private String resumeStatus;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long resumeRequestedBy;
    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String resumeSnapshotJson;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
