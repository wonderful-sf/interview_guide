package com.scnu.interview_guide.modules.assistant.dto;

public record AssistantMockInterviewResult(String sessionId, String skillName, String difficulty,
                                           int totalQuestions, String resumeLabel) {}
