package com.scnu.interview_guide.modules.auth.security;

import com.scnu.interview_guide.modules.auth.enums.AccountRole;

import java.io.Serializable;

public record AccountPrincipal(Long id, AccountRole role, long sessionVersion) implements Serializable {}
