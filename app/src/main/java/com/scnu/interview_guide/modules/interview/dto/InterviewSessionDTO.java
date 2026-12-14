package com.scnu.interview_guide.modules.interview.dto;

import java.util.List;

public record InterviewSessionDTO(String sessionId, String resumeText, int totalQuestions,
        int currentQuestionIndex, List<InterviewQuestionDTO> questions, String status,
        Long knowledgeBaseId, String interviewCategory, String mode) {
    public InterviewSessionDTO(String sessionId, String resumeText, int totalQuestions, int currentQuestionIndex,
            List<InterviewQuestionDTO> questions, String status, Long knowledgeBaseId, String interviewCategory) {
        this(sessionId, resumeText, totalQuestions, currentQuestionIndex, questions, status, knowledgeBaseId, interviewCategory, "STATIC");
    }
}
