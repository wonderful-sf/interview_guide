package com.scnu.interview_guide.modules.interview.dto;

import java.time.LocalDateTime;
import java.util.List;

public record InterviewDetailDTO(Long id, String sessionId, int totalQuestions, String status,
        String evaluateStatus, String evaluateError, Integer overallScore, String sourceType,
        Long knowledgeBaseId, String overallFeedback, LocalDateTime createdAt, LocalDateTime completedAt,
        List<InterviewQuestionDTO> questions, List<String> strengths, List<String> improvements,
        List<InterviewReportDTO.ReferenceAnswer> referenceAnswers, List<AnswerDetailDTO> answers) {
    public record AnswerDetailDTO(int questionIndex, String question, String category, String userAnswer,
            Integer score, String feedback, String referenceAnswer, List<String> keyPoints,
            LocalDateTime answeredAt) {}
}
