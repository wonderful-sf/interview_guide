package com.scnu.interview_guide.modules.auth;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class AccountPolicy {
    public static final String USERNAME_PATTERN = "[a-zA-Z0-9_]{3,32}";

    private AccountPolicy() {}

    public static String normalizeUsername(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    public static void validateUsername(String username) {
        if (username == null || !username.matches(USERNAME_PATTERN)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "账号须为 3–32 位字母、数字或下划线");
        }
    }

    public static void validateNewPassword(String password) {
        if (password == null || password.isBlank() || password.length() < 6
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密码至少 6 位，且 UTF-8 编码不超过 72 字节");
        }
    }
}
