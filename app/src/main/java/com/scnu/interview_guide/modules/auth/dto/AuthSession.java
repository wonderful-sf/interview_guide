package com.scnu.interview_guide.modules.auth.dto;

public record AuthSession(AccountView account, String csrfToken, boolean sharedWorkspaceEnabled) {}
