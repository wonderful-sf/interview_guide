package com.scnu.interview_guide.modules.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

public class AccountSessionFilter extends OncePerRequestFilter {
    private final AccountMapper accounts;
    private final ObjectMapper json;

    public AccountSessionFilter(AccountMapper accounts, ObjectMapper json) {
        this.accounts = accounts;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken
                || !(authentication.getPrincipal() instanceof AccountPrincipal principal)) {
            chain.doFilter(request, response);
            return;
        }

        AccountEntity account = accounts.selectById(principal.id());
        if (isCurrent(account, principal)) {
            chain.doFilter(request, response);
            return;
        }

        SecurityContextHolder.clearContext();
        var session = request.getSession(false);
        if (session != null) session.invalidate();

        if (request.getRequestURI().substring(request.getContextPath().length()).startsWith("/api/auth/")) {
            chain.doFilter(request, response);
            return;
        }

        response.setStatus(ErrorCode.UNAUTHORIZED.getCode());
        response.setContentType("application/json;charset=UTF-8");
        json.writeValue(response.getOutputStream(), Result.error(ErrorCode.UNAUTHORIZED));
    }

    private boolean isCurrent(AccountEntity account, AccountPrincipal principal) {
        return account != null && account.isEnabled()
                && account.getSessionVersion() != null
                && account.getSessionVersion() == principal.sessionVersion();
    }
}
