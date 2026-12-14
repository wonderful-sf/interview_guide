package com.scnu.interview_guide.modules.auth.config;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.interview.service.AdaptiveInterviewService;
import com.scnu.interview_guide.modules.interview.service.InterviewHistoryService;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import reactor.core.publisher.Flux;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(com.scnu.interview_guide.modules.interview.InterviewController.class)
@Import({AuthConfig.class, JacksonConfig.class})
@EnableWebSecurity
@TestPropertySource(properties = "app.auth.shared-workspace-enabled=false")
class AdaptiveInterviewRoutingTests {
    private static final String CSRF = "adaptive-routing-csrf";
    private static final String PATH = "/api/interview/sessions/adaptive";
    private static final String BODY = """
            {"skillId":"java","difficulty":"mid"}
            """;
    @Autowired MockMvc mvc;
    @Autowired HttpSessionCsrfTokenRepository csrfTokens;
    @MockitoBean AccountMapper accounts;
    @MockitoBean AccountService accountService;
    @MockitoBean InterviewSessionService sessions;
    @MockitoBean InterviewHistoryService history;
    @MockitoBean InterviewPersistenceService persistence;
    @MockitoBean AdaptiveInterviewService adaptive;

    @Test void candidateMayCreateAdaptiveInterviewWhenSharedWorkspaceIsDisabled() throws Exception {
        when(adaptive.create(eq(2L), any())).thenReturn(Flux.empty());
        mvc.perform(post(PATH).session(session(2L, AccountRole.CANDIDATE)).header("X-CSRF-TOKEN", CSRF)
                .contentType("application/json").content(BODY)).andExpect(status().isOk());
        verify(adaptive).create(eq(2L), any());
    }

    @Test void otherRolesAndAnonymousRemainBlocked() throws Exception {
        mvc.perform(post(PATH).session(session(1L, AccountRole.HR)).header("X-CSRF-TOKEN", CSRF)
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        mvc.perform(post(PATH).header("X-CSRF-TOKEN", CSRF).contentType("application/json").content(BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(adaptive);
    }

    private MockHttpSession session(long id, AccountRole role) {
        var account = new AccountEntity(); account.setEnabled(true); account.setSessionVersion(0L);
        when(accounts.selectById(id)).thenReturn(account);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new AccountPrincipal(id, role, 0), null, AuthorityUtils.createAuthorityList("ROLE_" + role.name())));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        var request = new MockHttpServletRequest(); request.setSession(session);
        csrfTokens.saveToken(new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", CSRF), request, new MockHttpServletResponse());
        return session;
    }
}
