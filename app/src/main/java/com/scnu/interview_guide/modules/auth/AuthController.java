package com.scnu.interview_guide.modules.auth;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.dto.AuthDTO;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AccountService accounts;
    private final HttpSessionSecurityContextRepository sessions;
    private final HttpSessionCsrfTokenRepository csrf;
    private final boolean sharedWorkspace;

    public AuthController(AccountService accounts, HttpSessionSecurityContextRepository sessions,
                          HttpSessionCsrfTokenRepository csrf,
                          @Value("${app.auth.shared-workspace-enabled:false}") boolean sharedWorkspace) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.csrf = csrf;
        this.sharedWorkspace = sharedWorkspace;
    }

    @GetMapping("/session")
    public Result<AuthDTO.Session> session(@AuthenticationPrincipal AuthDTO.Account account,
                                           @RequestAttribute(name = "_csrf") CsrfToken token) {
        return Result.success(view(account, token));
    }

    @PostMapping("/register")
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 6, interval = 10, timeUnit = TimeUnit.MINUTES)
    public Result<Void> register(@Valid @RequestBody AuthDTO.Credentials input) {
        accounts.register(input);
        return Result.success();
    }

    @PostMapping("/login")
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 12, interval = 1, timeUnit = TimeUnit.MINUTES)
    public Result<AuthDTO.Session> login(@Valid @RequestBody AuthDTO.Credentials input,
                                         HttpServletRequest request, HttpServletResponse response) {
        var account = accounts.authenticate(input);
        request.getSession();
        request.changeSessionId();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(account, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + account.role().name()))));
        SecurityContextHolder.setContext(context);
        sessions.saveContext(context, request, response);
        var token = csrf.generateToken(request);
        csrf.saveToken(token, request, response);
        return Result.success(view(account, token));
    }

    @PostMapping("/logout")
    public Result<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        var logout = new SecurityContextLogoutHandler();
        logout.setSecurityContextRepository(sessions);
        logout.logout(request, response, SecurityContextHolder.getContext().getAuthentication());
        return Result.success();
    }

    private AuthDTO.Session view(AuthDTO.Account account, CsrfToken token) {
        return new AuthDTO.Session(account, token.getToken(),
                account != null && account.role() == AccountRole.CANDIDATE && sharedWorkspace);
    }
}
