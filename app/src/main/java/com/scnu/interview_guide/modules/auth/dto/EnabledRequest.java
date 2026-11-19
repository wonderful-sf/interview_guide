package com.scnu.interview_guide.modules.auth.dto;

import jakarta.validation.constraints.NotNull;

public record EnabledRequest(@NotNull(message = "请选择账号状态") Boolean enabled) {}
