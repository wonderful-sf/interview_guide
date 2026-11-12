package com.scnu.interview_guide.modules.resume.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 简历文件与解析文本的数据库记录
 */
@Data
@TableName("resumes")
public class ResumeEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    // 文件内容的 SHA-256 哈希值，用于去重
    private String fileHash;

    private String originalFilename;

    private Long fileSize;

    private String contentType;

    private String storageKey;

    private String storageUrl;

    private String resumeText;

    private LocalDateTime uploadedAt;

    private LocalDateTime lastAccessedAt;

    private Integer accessCount;
}
