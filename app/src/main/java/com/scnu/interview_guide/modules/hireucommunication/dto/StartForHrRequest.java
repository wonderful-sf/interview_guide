package com.scnu.interview_guide.modules.hireucommunication.dto;

import jakarta.validation.constraints.NotNull;

public record StartForHrRequest(@NotNull Long jobId) {}
