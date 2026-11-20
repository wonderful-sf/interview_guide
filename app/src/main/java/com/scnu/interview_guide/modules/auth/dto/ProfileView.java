package com.scnu.interview_guide.modules.auth.dto;

import com.scnu.interview_guide.modules.auth.enums.AccountRole;

public record ProfileView(Long id, String username, String nickname, AccountRole role, String avatarUrl,
                          String phone, String wechat, String greetingMessage) {}
