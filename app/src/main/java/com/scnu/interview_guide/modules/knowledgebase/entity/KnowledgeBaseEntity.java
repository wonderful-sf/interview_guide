package com.scnu.interview_guide.modules.knowledgebase.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 文档元数据与已清理的正文；原文件保存在对象存储。 */
@Data
@TableName("knowledge_bases")
public class KnowledgeBaseEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String fileHash;
    private String name;
    private String category;
    private String originalFilename;
    private Long fileSize;
    private String contentType;
    private String storageKey;
    private String storageUrl;
    private String documentText;
    private Integer textLength;
    private LocalDateTime uploadedAt;
    private LocalDateTime lastAccessedAt;
    private Integer accessCount;
    private Integer questionCount;
    private String vectorStatus;
    private String vectorError;
    private Integer chunkCount;
    private String vectorAttemptId;
    private LocalDateTime vectorUpdatedAt;
    private Integer vectorRecoveryCount;
    private String questionGenStatus;
    private String questionGenTaskId;
    private String questionGenAttemptId;
    private String questionGenConfig;
    private String questionGenError;
    private String questionGenMessage;
    private Integer questionGenSavedCount;
    private Integer questionGenSkippedCount;
    private Integer questionGenRecoveryCount;
    private LocalDateTime questionGenUpdatedAt;
}
