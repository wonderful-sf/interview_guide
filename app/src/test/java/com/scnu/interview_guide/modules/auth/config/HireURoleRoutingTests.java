package com.scnu.interview_guide.modules.auth.config;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.auth.service.ProfileService;
import com.scnu.interview_guide.modules.hireucommunication.HireUConversationController;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireujob.HrJobController;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({HireUConversationController.class, HrJobController.class})
@Import({AuthConfig.class, JacksonConfig.class})
@EnableWebSecurity
class HireURoleRoutingTests {
    private static final String CONVERSATIONS = "/api/hireu/conversations";
    private static final String CSRF = "role-routing-test";

    @Autowired private MockMvc mvc;
    @Autowired private HttpSessionCsrfTokenRepository csrfTokens;
    @MockitoBean private AccountMapper accounts;
    @MockitoBean private AccountService accountService;
    @MockitoBean private ProfileService profiles;
    @MockitoBean private HireUJobService jobs;
    @MockitoBean private HireUConversationService conversations;

    @Test
    void conversationRoutesEnforceTheRoleOfEachAction() throws Exception {
        var hr = session(1L, AccountRole.HR);
        var candidate = session(2L, AccountRole.CANDIDATE);
        for (String path : List.of("/from-job/1", "/1/resume/send", "/1/resume/respond")) {
            mvc.perform(post(CONVERSATIONS + path).session(hr).header("X-CSRF-TOKEN", CSRF))
                    .andExpect(status().isForbidden());
        }
        for (String path : List.of("/from-resume/1", "/1/resume/request")) {
            mvc.perform(post(CONVERSATIONS + path).session(candidate).header("X-CSRF-TOKEN", CSRF))
                    .andExpect(status().isForbidden());
        }
        for (String path : List.of("/1/resume/file", "/1/resume.pdf")) {
            mvc.perform(get(CONVERSATIONS + path).session(candidate)).andExpect(status().isForbidden());
            mvc.perform(head(CONVERSATIONS + path).session(candidate)).andExpect(status().isForbidden());
        }
        mvc.perform(get(CONVERSATIONS).session(session(3L, AccountRole.ADMIN))).andExpect(status().isForbidden());
        verifyNoInteractions(conversations);
        mvc.perform(get(CONVERSATIONS).session(hr)).andExpect(status().isOk());
        mvc.perform(get(CONVERSATIONS).session(candidate)).andExpect(status().isOk());
    }

    @Test
    void candidateCannotCreateOrDeleteAnHrJob() throws Exception {
        var candidate = session(2L, AccountRole.CANDIDATE);
        mvc.perform(post("/api/hr/jobs").session(candidate).header("X-CSRF-TOKEN", CSRF))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/hr/jobs/99").session(candidate).header("X-CSRF-TOKEN", CSRF))
                .andExpect(status().isForbidden());
        verifyNoInteractions(jobs);
    }

    private MockHttpSession session(long id, AccountRole role) {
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
