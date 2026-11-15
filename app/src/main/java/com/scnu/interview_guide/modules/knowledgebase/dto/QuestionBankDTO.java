package com.scnu.interview_guide.modules.knowledgebase.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;

/** 与原题库页面一致的题目、追问和生成任务协议。 */
public final class QuestionBankDTO {
    private QuestionBankDTO() {}
    public enum QuestionStatus { DRAFT, ACTIVE, ARCHIVED, STALE }
    public record FollowUp(@NotBlank String question, String referenceAnswer, List<String> keyPoints, String scoringRubric) {}
    public record SaveQuestionRequest(String difficulty, @Size(max=64) String type,
            @Size(max=64) String category, String question, @Size(max=300) String topicSummary,
            String referenceAnswer, List<String> keyPoints, String scoringRubric,
            @Valid List<FollowUp> followUps, String sourceContext, QuestionStatus status) {}
    public record UpdateStatusRequest(@NotNull QuestionStatus status) {}
    public record QuestionDTO(Long id, Long knowledgeBaseId, String knowledgeBaseName, String skillId,
            String difficulty, String type, String category, String question, String topicSummary,
            String referenceAnswer, List<String> keyPoints, String scoringRubric, List<FollowUp> followUps,
            String sourceContext, String status, LocalDateTime createdAt, LocalDateTime updatedAt) {}
    public record CategoryCount(String category, long count) {}
    public record GenerateRequest(@Pattern(regexp="junior|mid|senior") String difficulty,
            @Min(1) @Max(30) int questionCount, @Min(0) @Max(5) Integer followUpCount,
            @NotNull @Min(1) @Max(5) Integer categoryLimit, @Size(max=64) String llmProvider) {}
    public record GenerationConfig(String difficulty, int questionCount, int followUpCount, int categoryLimit, String llmProvider) {}
    public record GenerationStatus(Long knowledgeBaseId, String questionGenStatus, String questionGenTaskId,
            GenerationConfig questionGenConfig, int savedCount, int skippedCount, String message, String error,
            LocalDateTime updatedAt) {}
    public record GeneratedQuestions(List<GeneratedQuestion> questions) {}
    public record GeneratedQuestion(String category, String type, String question, String topicSummary,
            String referenceAnswer, List<String> keyPoints, String scoringRubric, List<FollowUp> followUps) {}
}
