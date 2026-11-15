package com.scnu.interview_guide.modules.interview.dto;

import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import java.time.LocalDateTime;

public record SessionListItemDTO(String sessionId, String skillId, String difficulty, Long resumeId,
        int totalQuestions, String status, String evaluateStatus, String evaluateError,
        Integer overallScore, String sourceType, Long knowledgeBaseId, String interviewCategory,
        LocalDateTime createdAt, LocalDateTime completedAt) {
    public static SessionListItemDTO from(InterviewSessionEntity e) {
        return new SessionListItemDTO(e.getSessionId(), e.getSkillId(), e.getDifficulty(), e.getResumeId(),
                e.getTotalQuestions(), e.getStatus(), e.getEvaluateStatus(), e.getEvaluateError(),
                e.getOverallScore(), e.getSourceType(), e.getKnowledgeBaseId(), e.getInterviewCategory(),
                e.getCreatedAt(), e.getCompletedAt());
    }
}
