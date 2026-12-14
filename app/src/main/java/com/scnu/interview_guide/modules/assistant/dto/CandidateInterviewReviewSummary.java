package com.scnu.interview_guide.modules.assistant.dto;

import java.time.LocalDateTime;
import java.util.List;

/** 求职助手可读取的本人模拟面试复盘摘要，不包含参考答案或用户作答原文。 */
public record CandidateInterviewReviewSummary(
        String sessionId,
        String skillName,
        String difficulty,
        String status,
        String evaluateStatus,
        Integer overallScore,
        String overallFeedback,
        List<String> strengths,
        List<String> improvements,
        List<LowScoreQuestion> lowScoreQuestions,
        LocalDateTime createdAt
) {
    public record LowScoreQuestion(String category, String question, Integer score, String feedback) {}
}
