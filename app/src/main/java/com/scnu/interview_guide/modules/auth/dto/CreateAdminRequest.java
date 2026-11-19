package com.scnu.interview_guide.modules.auth.dto;

import com.scnu.interview_guide.modules.auth.AccountPolicy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateAdminRequest(
        @NotBlank(message = "请输入账号")
        @Pattern(regexp = AccountPolicy.USERNAME_PATTERN, message = "账号须为 3–32 位字母、数字或下划线")
        String username,
        @NotBlank(message = "请输入初始密码") @Size(max = 72, message = "密码过长") String password) {
    @Override
    public String toString() {
        return "CreateAdminRequest[redacted]";
    }
}
