package com.scnu.interview_guide.modules.auth.config;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.auth.service.ProfileService;
import com.scnu.interview_guide.modules.knowledgebase.KnowledgeBaseController;
import com.scnu.interview_guide.modules.knowledgebase.RagChatController;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseDeleteService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseListService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseQueryService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseUploadService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorEnqueueService;
import com.scnu.interview_guide.modules.knowledgebase.service.RagChatSessionService;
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
import reactor.core.publisher.Flux;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 知识库与问答助手只对 ADMIN 和 CANDIDATE 开放，HR 一律 403。 */
@WebMvcTest({KnowledgeBaseController.class, RagChatController.class})
@Import({AuthConfig.class, JacksonConfig.class})
@EnableWebSecurity
class KnowledgeBaseRoleRoutingTests {
    private static final String CSRF = "knowledgebase-role-test";
    private static final String QUERY = """
            {"knowledgeBaseIds":[1],"question":"事务隔离级别有哪些？"}
            """;

    @Autowired private MockMvc mvc;
    @Autowired private HttpSessionCsrfTokenRepository csrfTokens;
    @MockitoBean private AccountMapper accounts;
    @MockitoBean private AccountService accountService;
    @MockitoBean private ProfileService profiles;
    @MockitoBean private FileStorageService storage;
    @MockitoBean private KnowledgeBaseUploadService uploads;
    @MockitoBean private KnowledgeBaseListService lists;
    @MockitoBean private KnowledgeBaseDeleteService deletes;
    @MockitoBean private KnowledgeBaseVectorEnqueueService enqueues;
    @MockitoBean private KnowledgeBaseQueryService queries;
    @MockitoBean private RagChatSessionService sessions;

    @Test
    void hrCannotReachKnowledgeBaseOrRagChat() throws Exception {
        var hr = session(1L, AccountRole.HR);
        mvc.perform(get("/api/knowledgebase/list").session(hr)).andExpect(status().isForbidden());
        mvc.perform(get("/api/rag-chat/sessions").session(hr)).andExpect(status().isForbidden());
        mvc.perform(post("/api/knowledgebase/query").session(hr).header("X-CSRF-TOKEN", CSRF)
                .contentType("application/json").content(QUERY)).andExpect(status().isForbidden());
        mvc.perform(post("/api/knowledgebase/query/stream").session(hr).header("X-CSRF-TOKEN", CSRF)
                .contentType("application/json").content(QUERY)).andExpect(status().isForbidden());
        verifyNoInteractions(lists, queries, sessions);
    }

    @Test
    void candidateAndAdminKeepFullAccess() throws Exception {
        when(lists.listKnowledgeBases(any(), any())).thenReturn(List.of());
        when(queries.answerQuestionStream(any(), any())).thenReturn(Flux.empty());
        for (AccountRole role : List.of(AccountRole.CANDIDATE, AccountRole.ADMIN)) {
            var session = session(role == AccountRole.CANDIDATE ? 2L : 3L, role);
            mvc.perform(get("/api/knowledgebase/list").session(session)).andExpect(status().isOk());
            mvc.perform(get("/api/rag-chat/sessions").session(session)).andExpect(status().isOk());
            mvc.perform(post("/api/knowledgebase/query").session(session).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(QUERY)).andExpect(status().isOk());
            mvc.perform(post("/api/knowledgebase/query/stream").session(session).header("X-CSRF-TOKEN", CSRF)
                    .contentType("application/json").content(QUERY)).andExpect(status().isOk());
        }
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
