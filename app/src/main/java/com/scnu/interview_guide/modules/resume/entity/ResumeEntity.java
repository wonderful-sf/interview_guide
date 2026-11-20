package com.scnu.interview_guide.modules.resume.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.scnu.interview_guide.common.model.AsyncTaskStatus;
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
    private Long accountId;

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

    /**
     * AI 分析状态
     */
    private String analyzeStatus;

    /**
     * 分析错误信息（失败时）
     */
    private String analyzeError;

    private String analyzeAttemptId;

    private LocalDateTime analyzeUpdatedAt;

    private Integer analyzeRecoveryCount;

    /**
     * 获取分析状态枚举
     */
    public AsyncTaskStatus getAnalyzeStatusEnum() {
        if (analyzeStatus == null) {
            return AsyncTaskStatus.PENDING;
        }
        if ("SUCCESS".equals(analyzeStatus)) {
            return AsyncTaskStatus.COMPLETED;
        }
        try {
            return AsyncTaskStatus.valueOf(analyzeStatus);
        } catch (IllegalArgumentException e) {
            return AsyncTaskStatus.PENDING;
        }
    }

    /**
     * 设置分析状态
     */
    public void setAnalyzeStatusEnum(AsyncTaskStatus status) {
        this.analyzeStatus = status != null ? status.name() : null;
    }
}
