package com.scnu.interview_guide.modules.auth.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.infrastructure.ai.AiServiceProperties;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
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
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AuthProperties.class, AiServiceProperties.class})
public class AuthConfig {
    private static final List<IpAddressMatcher> ASSISTANT_TOOL_NETWORKS = List.of(
            new IpAddressMatcher("127.0.0.1"), new IpAddressMatcher("::1"),
            new IpAddressMatcher("10.0.0.0/8"), new IpAddressMatcher("172.16.0.0/12"),
            new IpAddressMatcher("192.168.0.0/16"));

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
                                      AuthProperties properties,
                                      AiServiceProperties aiService) throws Exception {
        var endpoints = PathPatternRequestMatcher.withDefaults();
        var login = endpoints.matcher(HttpMethod.POST, "/api/auth/login");
        var register = endpoints.matcher(HttpMethod.POST, "/api/auth/register");
        var assistantTools = endpoints.matcher("/internal/v1/assistant-tools/**");
        AuthorizationManager<RequestAuthorizationContext> assistantToolAccess =
                (authentication, context) -> new AuthorizationDecision(
                        isAssistantToolPeer(context.getRequest().getRemoteAddr())
                                && matchesInternalToken(aiService, context.getRequest()
                                .getHeader(PythonAiClient.INTERNAL_TOKEN_HEADER)));
        var trust = new AuthenticationTrustResolverImpl();
        var security = http
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.securityContextRepository(sessions))
                .csrf(config -> config.csrfTokenRepository(csrf)
                        .ignoringRequestMatchers(assistantTools)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .exceptionHandling(config -> config
                        .authenticationEntryPoint((request, response, error) -> writeError(json, response,
                                assistantTools.matches(request) ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, error) -> {
                            // 未登录业务请求（含无 CSRF 的写操作）也应明确提示登录。
                            boolean publicAuth = login.matches(request) || register.matches(request);
                            boolean signedIn = trust.isAuthenticated(SecurityContextHolder.getContext().getAuthentication());
                            ErrorCode code = !assistantTools.matches(request) && !signedIn && !publicAuth
                                    ? ErrorCode.UNAUTHORIZED : ErrorCode.FORBIDDEN;
                            writeError(json, response, code);
                        }))
                .authorizeHttpRequests(auth -> {
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                            .requestMatchers(assistantTools).access(assistantToolAccess)
                            .requestMatchers(HttpMethod.GET, "/api/auth/session", "/actuator/health").permitAll()
                            .requestMatchers(login, register).permitAll()
                            .requestMatchers(HttpMethod.POST, "/api/auth/logout").authenticated()
                            .requestMatchers("/api/auth/**").denyAll()
                            .requestMatchers("/api/profile/**").authenticated()
                            .requestMatchers(HttpMethod.GET, "/api/jobs", "/api/jobs/**").hasRole("CANDIDATE")
                            .requestMatchers("/api/hr/jobs/**").hasRole("HR")
                            .requestMatchers("/api/hr/resumes/**").hasRole("HR")
                            .requestMatchers("/api/candidate/resume/**").hasRole("CANDIDATE")
                            .requestMatchers("/api/resumes", "/api/resumes/**").hasRole("CANDIDATE")
                            .requestMatchers(HttpMethod.POST, "/api/hireu/conversations/from-job/{jobId}",
                                    "/api/hireu/conversations/{id}/resume/respond",
                                    "/api/hireu/conversations/{id}/resume/send").hasRole("CANDIDATE")
                            .requestMatchers(HttpMethod.POST, "/api/hireu/conversations/from-resume/{candidateId}",
                                    "/api/hireu/conversations/{id}/resume/request").hasRole("HR")
                            .requestMatchers(HttpMethod.GET, "/api/hireu/conversations/{id}/resume/file",
                                    "/api/hireu/conversations/{id}/resume.pdf").hasRole("HR")
                            .requestMatchers(HttpMethod.HEAD, "/api/hireu/conversations/{id}/resume/file",
                                    "/api/hireu/conversations/{id}/resume.pdf").hasRole("HR")
                            .requestMatchers("/api/hireu/conversations/**").hasAnyRole("HR", "CANDIDATE")
                            .requestMatchers(HttpMethod.POST, "/api/assistant/sessions/{id}/messages/stream",
                                    "/api/assistant/sessions/{id}/confirm/stream")
                            .hasAnyRole("HR", "CANDIDATE")
                            .requestMatchers("/api/assistant/memories", "/api/assistant/memories/**")
                            .hasAnyRole("HR", "CANDIDATE")
                            .requestMatchers("/api/assistant/sessions", "/api/assistant/sessions/**")
                            .hasAnyRole("HR", "CANDIDATE")
                            .requestMatchers("/api/interview/sessions/{id:[a-f0-9]{16}}",
                                    "/api/interview/sessions/{id:[a-f0-9]{16}}/**").hasRole("CANDIDATE")
                            .requestMatchers("/api/interview/sessions/adaptive",
                                    "/api/interview/sessions/adaptive/**").hasRole("CANDIDATE")
                            .requestMatchers("/api/admin/accounts/**").hasRole("ADMIN")
                            .requestMatchers("/api/llm-provider", "/api/llm-provider/**").hasRole("ADMIN")
                            .requestMatchers("/api/rag-chat/sessions", "/api/rag-chat/sessions/**")
                            .hasAnyRole("ADMIN", "CANDIDATE")
                            .requestMatchers(HttpMethod.POST, "/api/knowledgebase/query", "/api/knowledgebase/query/stream")
                            .hasAnyRole("ADMIN", "CANDIDATE")
                            .requestMatchers(HttpMethod.GET, "/api/knowledgebase/list", "/api/knowledgebase/categories",
                                    "/api/knowledgebase/category/{category}", "/api/knowledgebase/uncategorized",
                                    "/api/knowledgebase/search", "/api/knowledgebase/stats", "/api/knowledgebase/{id:[0-9]+}",
                                    "/api/knowledgebase/{id:[0-9]+}/download", "/api/knowledgebase/{id:[0-9]+}/text",
                                    "/api/knowledgebase/{id:[0-9]+}/questions", "/api/knowledgebase/{id:[0-9]+}/questions/categories",
                                    "/api/knowledgebase/{id:[0-9]+}/questions/generation-status",
                                    "/api/knowledgebase/{id:[0-9]+}/interview-capacity")
                            .hasAnyRole("ADMIN", "CANDIDATE")
                            .requestMatchers("/api/knowledgebase", "/api/knowledgebase/**").hasRole("ADMIN")
                            .requestMatchers(HttpMethod.GET, "/actuator/metrics/**", "/actuator/info").hasRole("ADMIN");
                    if (properties.isSharedWorkspaceEnabled()) {
                        // 知识库面试仅在共享工作台开启时对求职者开放；关闭时落到 anyRequest().denyAll() 保持拒绝，
                        // 与前端 Layout.tsx 的门控一致，HR/ADMIN 始终 403。
                        auth.requestMatchers(HttpMethod.POST, "/api/knowledgebase-interviews/sessions")
                                .hasRole("CANDIDATE");
                        auth.requestMatchers("/api/**").hasRole("CANDIDATE");
                    }
                    auth.anyRequest().denyAll();
                });
        security.addFilterBefore(new AccountSessionFilter(accounts, json), AuthorizationFilter.class);
        return security.build();
    }

    private static boolean isAssistantToolPeer(String remoteAddress) {
        if (remoteAddress == null) return false;
        try {
            // 仅使用连接来源地址。IPv4 映射地址也按其实际 IPv4 网段判断。
            String literal = InetAddress.ofLiteral(remoteAddress).getHostAddress();
            return ASSISTANT_TOOL_NETWORKS.stream().anyMatch(network -> network.matches(literal));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    /** 未配置内部令牌时保持本地无鉴权运行；配置后缺失或不匹配一律拒绝，并使用常量时间比对。 */
    private static boolean matchesInternalToken(AiServiceProperties aiService, String provided) {
        if (!aiService.isTokenEnabled()) return true;
        if (provided == null) return false;
        return MessageDigest.isEqual(aiService.trimmedToken().getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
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
