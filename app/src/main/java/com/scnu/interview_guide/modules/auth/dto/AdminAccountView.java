package com.scnu.interview_guide.modules.auth.dto;

import com.scnu.interview_guide.modules.auth.enums.AccountRole;

import java.time.LocalDateTime;

public record AdminAccountView(Long id, String username, String nickname, AccountRole role,
                              boolean enabled, LocalDateTime createdAt) {}
