package com.scnu.interview_guide.modules.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PasswordChangeRequest(
        @NotBlank(message = "请输入当前密码") @Size(max = 72, message = "密码过长") String currentPassword,
        @NotBlank(message = "请输入新密码") @Size(max = 72, message = "密码过长") String newPassword) {
    @Override
    public String toString() {
        return "PasswordChangeRequest[redacted]";
    }
}
