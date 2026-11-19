package com.scnu.interview_guide.modules.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountSessionFilterTests {
    @Mock AccountMapper accounts;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void disabledAccountInvalidatesSessionAndRejectsNextBusinessRequest() throws Exception {
        var principal = new AccountPrincipal(8L, AccountRole.HR, 2L);
        var account = new AccountEntity();
        account.setId(8L);
        account.setEnabled(false);
        account.setSessionVersion(3L);
        when(accounts.selectById(8L)).thenReturn(account);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_HR"))));

        var request = new MockHttpServletRequest();
        request.setRequestURI("/api/hr/jobs");
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);
        var response = new MockHttpServletResponse();
        AtomicBoolean continued = new AtomicBoolean();
        FilterChain chain = (servletRequest, servletResponse) -> continued.set(true);

        new AccountSessionFilter(accounts, new ObjectMapper()).doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();
        assertThat(continued).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
