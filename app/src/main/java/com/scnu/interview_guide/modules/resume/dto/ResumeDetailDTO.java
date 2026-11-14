package com.scnu.interview_guide.modules.resume.dto;

import com.scnu.interview_guide.common.model.AsyncTaskStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 简历详情DTO
 */
public record ResumeDetailDTO(
    Long id,
    String filename,
    Long fileSize,
    String contentType,
    String storageUrl,
    LocalDateTime uploadedAt,
    Integer accessCount,
    String resumeText,
    AsyncTaskStatus analyzeStatus,
    String analyzeError,
    List<AnalysisHistoryDTO> analyses,
    List<InterviewHistoryItemDTO> interviews
) {
    /**
     * 分析历史DTO
     */
    public record AnalysisHistoryDTO(
        Long id,
        Integer overallScore,
        Integer contentScore,
        Integer structureScore,
        Integer skillMatchScore,
        Integer expressionScore,
        Integer projectScore,
        String summary,
        LocalDateTime analyzedAt,
        List<String> strengths,
        List<Object> suggestions
    ) {}

    /**
     * 面试历史项DTO
     */
    public record InterviewHistoryItemDTO(
        Long id,
        String sessionId,
        Integer totalQuestions,
        String status,
        String evaluateStatus,
        String evaluateError,
        Integer overallScore,
        LocalDateTime createdAt,
        LocalDateTime completedAt
    ) {}
}
