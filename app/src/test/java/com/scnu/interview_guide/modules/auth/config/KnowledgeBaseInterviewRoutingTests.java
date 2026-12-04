package com.scnu.interview_guide.modules.auth.config;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.interview.dto.InterviewSessionDTO;
import com.scnu.interview_guide.modules.knowledgebase.KnowledgeBaseInterviewController;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseInterviewService;
import org.junit.jupiter.api.Nested;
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

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 知识库面试创建入口与前端 Layout.tsx 的门控一致：
 * 关闭共享工作台时任何人都不可用；开启时只有 CANDIDATE 放行，HR/ADMIN 均为 403。
 */
@WebMvcTest(KnowledgeBaseInterviewController.class)
@Import({AuthConfig.class, JacksonConfig.class})
@EnableWebSecurity
class KnowledgeBaseInterviewRoutingTests {
    private static final String CSRF = "knowledgebase-interview-role-test";
    private static final String BODY = """
            {"knowledgeBaseId":1,"mainQuestionCount":1,"followUpCount":0}
            """;
    private static final String PATH = "/api/knowledgebase-interviews/sessions";

    @Nested
    @TestPropertySource(properties = "app.auth.shared-workspace-enabled=false")
    class SharedWorkspaceDisabled extends Base {
        @Test
        void candidateIsRejectedBecauseTheFeatureIsGatedOff() throws Exception {
            mvc.perform(post(PATH).session(session(2L, AccountRole.CANDIDATE)).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
            verifyNoInteractions(interviews);
        }

        @Test
        void hrAndAdminAreRejected() throws Exception {
            mvc.perform(post(PATH).session(session(1L, AccountRole.HR)).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
            mvc.perform(post(PATH).session(session(3L, AccountRole.ADMIN)).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
            verifyNoInteractions(interviews);
        }

        @Test
        void anonymousIsUnauthorized() throws Exception {
            mvc.perform(post(PATH).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isUnauthorized());
            verifyNoInteractions(interviews);
        }
    }

    @Nested
    @TestPropertySource(properties = "app.auth.shared-workspace-enabled=true")
    class SharedWorkspaceEnabled extends Base {
        @Test
        void candidateIsAllowedAndOwnerIsPassedToTheService() throws Exception {
            when(interviews.createSession(any(), anyLong())).thenReturn(
                    new InterviewSessionDTO("0123456789abcdef", "", 1, 0, List.of(), "CREATED", 1L, "Redis"));
            mvc.perform(post(PATH).session(session(2L, AccountRole.CANDIDATE)).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isOk());
            org.mockito.Mockito.verify(interviews).createSession(any(), org.mockito.ArgumentMatchers.eq(2L));
        }

        @Test
        void hrAndAdminStayForbidden() throws Exception {
            mvc.perform(post(PATH).session(session(1L, AccountRole.HR)).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
            mvc.perform(post(PATH).session(session(3L, AccountRole.ADMIN)).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
            verifyNoInteractions(interviews);
        }
    }

    abstract static class Base {
        @Autowired MockMvc mvc;
        @Autowired HttpSessionCsrfTokenRepository csrfTokens;
        @MockitoBean AccountMapper accounts;
        @MockitoBean AccountService accountService;
        @MockitoBean KnowledgeBaseInterviewService interviews;

        MockHttpSession session(long id, AccountRole role) {
            var account = new AccountEntity();
            account.setEnabled(true);
            account.setSessionVersion(0L);
            when(accounts.selectById(id)).thenReturn(account);

            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new AccountPrincipal(id, role, 0), null, AuthorityUtils.createAuthorityList("ROLE_" + role.name())));
            var session = new MockHttpSession();
            session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
            var request = new MockHttpServletRequest();
            request.setSession(session);
            csrfTokens.saveToken(new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", CSRF), request,
                    new MockHttpServletResponse());
            return session;
        }
    }
}
