package com.scnu.interview_guide.modules.interview.dto;

import jakarta.validation.constraints.*;

public record AdaptiveTurnRequest(@NotNull @Min(0) Integer expectedTurn,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String turnId,
        @Size(max = 50000) String answer, boolean finish) {}
