package com.scnu.interview_guide.modules.assistant.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

public record AssistantMockInterviewRequest(@NotNull @Positive Long accountId, String skillId,
                                            @Positive Long targetJobId, String jdText,
                                            @Pattern(regexp = "junior|mid|senior") String difficulty,
                                            @Min(3) @Max(12) Integer questionCount, Boolean useResume,
                                            @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestId) {
    public AssistantMockInterviewRequest {
        if (difficulty == null) difficulty = "mid";
        if (questionCount == null) questionCount = 6;
        if (useResume == null) useResume = false;
    }
}
