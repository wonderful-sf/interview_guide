package com.scnu.interview_guide.modules.interview.dto;

import jakarta.validation.constraints.*;

public record AdaptiveInterviewRequest(
        @NotBlank @Size(max = 100) String skillId,
        @NotBlank @Pattern(regexp = "junior|mid|senior") String difficulty,
        Long resumeId,
        @Size(max = 20000) String resumeText,
        @Size(max = 30000) String jobDescription,
        @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestId) {}
