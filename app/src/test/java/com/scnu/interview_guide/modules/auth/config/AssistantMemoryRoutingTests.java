package com.scnu.interview_guide.modules.auth.config;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.assistant.AssistantMemoryController;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMemoryDTO;
import com.scnu.interview_guide.modules.assistant.service.AssistantMemoryService;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AssistantMemoryController.class)
@Import({AuthConfig.class, JacksonConfig.class})
@EnableWebSecurity
class AssistantMemoryRoutingTests {
    private static final String CSRF = "memory-routing-test";
    @Autowired private MockMvc mvc;
    @Autowired private HttpSessionCsrfTokenRepository csrfTokens;
    @MockitoBean private AccountMapper accounts;
    @MockitoBean private AccountService accountService;
    @MockitoBean private AssistantMemoryService memories;

    @Test void rejectsAnonymousAdminAndUnprotectedDeletion() throws Exception {
        mvc.perform(get("/api/assistant/memories")).andExpect(status().isUnauthorized());
        var admin = session(1L, AccountRole.ADMIN);
        mvc.perform(get("/api/assistant/memories").session(admin)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/assistant/memories/key").session(admin).header("X-CSRF-TOKEN", CSRF))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/assistant/memories/key").session(session(2L, AccountRole.CANDIDATE)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(memories);
    }

    @Test void usesSignedInPrincipalForReadAndDelete() throws Exception {
        for (AccountRole role : List.of(AccountRole.CANDIDATE, AccountRole.HR)) {
            long id = role == AccountRole.CANDIDATE ? 21L : 31L;
            var signedIn = session(id, role);
            when(memories.list(id, role)).thenReturn(new AssistantMemoryDTO(true, List.of()));
            mvc.perform(get("/api/assistant/memories?accountId=999&role=admin").session(signedIn))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(true));
            mvc.perform(delete("/api/assistant/memories/key?accountId=999").session(signedIn)
                    .header("X-CSRF-TOKEN", CSRF)).andExpect(status().isOk());
            verify(memories).list(id, role);
            verify(memories).delete(id, role, "key");
        }
    }

    private MockHttpSession session(long id, AccountRole role) {
        var account = new AccountEntity(); account.setEnabled(true); account.setSessionVersion(0L);
        when(accounts.selectById(id)).thenReturn(account);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new AccountPrincipal(id, role, 0), null,
                AuthorityUtils.createAuthorityList("ROLE_" + role.name())));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        var request = new MockHttpServletRequest(); request.setSession(session);
        csrfTokens.saveToken(new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", CSRF), request, new MockHttpServletResponse());
        return session;
    }
}
