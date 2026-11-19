package com.scnu.interview_guide.modules.auth.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountSessionFilter;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.io.IOException;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    HttpSessionSecurityContextRepository hireuContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository hireuCsrfRepository() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean
    SecurityFilterChain hireuSecurity(HttpSecurity http, ObjectMapper json,
                                      AccountMapper accounts,
                                      HttpSessionSecurityContextRepository sessions,
                                      HttpSessionCsrfTokenRepository csrf,
                                      AuthProperties properties) throws Exception {
        var endpoints = PathPatternRequestMatcher.withDefaults();
        var login = endpoints.matcher(HttpMethod.POST, "/api/auth/login");
        var register = endpoints.matcher(HttpMethod.POST, "/api/auth/register");
        var trust = new AuthenticationTrustResolverImpl();
        var security = http
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.securityContextRepository(sessions))
                .csrf(config -> config.csrfTokenRepository(csrf)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .exceptionHandling(config -> config
                        .authenticationEntryPoint((request, response, error) -> writeError(json, response, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, error) -> {
                            // 未登录业务请求（含无 CSRF 的写操作）也应明确提示登录。
                            boolean publicAuth = login.matches(request) || register.matches(request);
                            boolean signedIn = trust.isAuthenticated(SecurityContextHolder.getContext().getAuthentication());
                            ErrorCode code = !signedIn && !publicAuth
                                    ? ErrorCode.UNAUTHORIZED : ErrorCode.FORBIDDEN;
                            writeError(json, response, code);
                        }))
                .authorizeHttpRequests(auth -> {
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                            .requestMatchers(HttpMethod.GET, "/api/auth/session", "/actuator/health").permitAll()
                            .requestMatchers(login, register).permitAll()
                            .requestMatchers(HttpMethod.POST, "/api/auth/logout").authenticated()
                            .requestMatchers("/api/auth/**").denyAll()
                            .requestMatchers("/api/profile/**").authenticated()
                            .requestMatchers(HttpMethod.GET, "/api/jobs", "/api/jobs/**").hasRole("CANDIDATE")
                            .requestMatchers("/api/hr/jobs/**").hasRole("HR")
                            .requestMatchers("/api/admin/accounts/**").hasRole("ADMIN")
                            .requestMatchers(HttpMethod.GET, "/actuator/metrics/**", "/actuator/info").hasRole("ADMIN");
                    if (properties.isSharedWorkspaceEnabled()) {
                        auth.requestMatchers("/api/**").hasRole("CANDIDATE");
                    }
                    auth.anyRequest().denyAll();
                });
        security.addFilterBefore(new AccountSessionFilter(accounts, json), AuthorizationFilter.class);
        return security.build();
    }

    @Bean
    ApplicationRunner adminBootstrap(AccountService accounts, AuthProperties properties) {
        return args -> {
            String username = properties.getAdmin().getUsername();
            String password = properties.getAdmin().getPassword();
            if (username.isEmpty() && password.isEmpty()) return;
            if (username.isEmpty() || password.isEmpty()) {
                throw new IllegalStateException("初始化平台管理员必须同时配置账号和密码");
            }
            accounts.bootstrapAdmin(username, password);
        };
    }

    private static void writeError(ObjectMapper json, HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.getCode());
        response.setContentType("application/json;charset=UTF-8");
        json.writeValue(response.getOutputStream(), Result.error(code));
    }
}
