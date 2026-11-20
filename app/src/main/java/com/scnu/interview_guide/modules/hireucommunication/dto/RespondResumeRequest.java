package com.scnu.interview_guide.modules.hireucommunication.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record RespondResumeRequest(@NotNull Boolean accepted, @Positive Long resumeId) {}
