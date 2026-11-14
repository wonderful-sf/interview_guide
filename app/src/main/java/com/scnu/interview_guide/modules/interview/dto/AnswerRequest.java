package com.scnu.interview_guide.modules.interview.dto;

import jakarta.validation.constraints.*;

public record AnswerRequest(@NotNull @Min(0) Integer questionIndex,
                           @NotNull @Size(max = 50000) String answer) {}
