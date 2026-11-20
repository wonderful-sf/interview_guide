package com.scnu.interview_guide.modules.hireucommunication.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record ShareResumeRequest(@NotNull @Positive Long resumeId) {}
