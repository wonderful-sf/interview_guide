package com.scnu.interview_guide.modules.knowledgebase.dto;

import jakarta.validation.constraints.*;
import java.util.List;

/** 与原项目知识库面试页面一致的创建请求及严格容量。 */
public final class KnowledgeBaseInterviewDTO {
    private KnowledgeBaseInterviewDTO() {}

    public record CreateRequest(@NotNull @Positive Long knowledgeBaseId,
            @Size(max=64) String category, String difficulty,
            @Min(1) @Max(20) int mainQuestionCount, @Min(0) @Max(5) int followUpCount,
            @Size(max=64) String llmProvider) {}

    public record Capacity(Long knowledgeBaseId, String category, String difficulty, int mainQuestionCount,
            List<CategoryOption> categories, List<FollowUpOption> followUpOptions) {}
    public record CategoryOption(String category, int availableQuestionCount) {}
    public record FollowUpOption(int followUpCount, int availableQuestionCount, boolean selectable) {}
}
