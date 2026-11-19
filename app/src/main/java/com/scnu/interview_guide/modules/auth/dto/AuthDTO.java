package com.scnu.interview_guide.modules.auth.dto;

import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AuthDTO {
    private AuthDTO() {}

    public static final String USERNAME_PATTERN = "[a-zA-Z0-9_]{3,32}";

    public record Credentials(
            @NotBlank(message = "请输入账号")
            @Pattern(regexp = USERNAME_PATTERN, message = "账号须为 3–32 位字母、数字或下划线") String username,
            @NotBlank(message = "请输入密码") @Size(max = 72, message = "密码过长") String password,
            @NotNull(message = "请选择身份") AccountRole role) {
        @Override public String toString() {
            return "Credentials[redacted]";
        }
    }

    public record Account(Long id, String username, AccountRole role) {}

    public record Session(Account account, String csrfToken, boolean sharedWorkspaceEnabled) {}
}
