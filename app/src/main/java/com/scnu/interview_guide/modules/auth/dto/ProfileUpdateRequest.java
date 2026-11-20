package com.scnu.interview_guide.modules.auth.dto;

import com.scnu.interview_guide.modules.auth.AccountPolicy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ProfileUpdateRequest(
        @NotBlank(message = "请输入账号")
        @Pattern(regexp = AccountPolicy.USERNAME_PATTERN, message = "账号须为 3–32 位字母、数字或下划线")
        String username,
        @NotBlank(message = "请输入昵称")
        @Size(max = 64, message = "昵称不能超过 64 个字符")
        String nickname,
        @Size(max = 40, message = "手机号不能超过 40 个字符") String phone,
        @Size(max = 80, message = "微信号不能超过 80 个字符") String wechat,
        @Size(max = 500, message = "招呼语不能超过 500 个字符") String greetingMessage) {}
