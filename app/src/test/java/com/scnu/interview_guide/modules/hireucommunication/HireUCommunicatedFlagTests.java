package com.scnu.interview_guide.modules.hireucommunication;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.auth.config.AuthConfig;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService.ConversationBrief;
import com.scnu.interview_guide.modules.hireujob.HireUJobController;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.hireuresume.HrResumeController;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 招聘广场与简历广场的「已沟通」标记只能由当前登录账号自己的会话决定。 */
@WebMvcTest({HireUJobController.class, HrResumeController.class})
@Import({AuthConfig.class, JacksonConfig.class})
@EnableWebSecurity
class HireUCommunicatedFlagTests {

    @Autowired private MockMvc mvc;
    @MockitoBean private AccountMapper accounts;
    @MockitoBean private AccountService accountService;
    @MockitoBean private HireUJobService jobs;
    @MockitoBean private OnlineResumeService resumes;
    @MockitoBean private HireUConversationService conversations;

    @Test
    void jobPlazaOnlyMarksJobsCommunicatedByTheSignedInCandidate() throws Exception {
        when(jobs.searchPublished(null, null)).thenReturn(List.of(job(10L), job(11L)));
        when(jobs.getPublished(10L)).thenReturn(job(10L));
        // 求职者 B 已沟通过岗位 10，但求职者 A 的查询只会得到自己的会话。
        when(conversations.findConversationIdsByJob(2L, List.of(10L, 11L))).thenReturn(Map.of());
        when(conversations.findConversationIdsByJob(3L, List.of(10L, 11L))).thenReturn(Map.of(10L, 77L));
        when(conversations.findConversationIdsByJob(3L, List.of(10L))).thenReturn(Map.of(10L, 77L));

        mvc.perform(get("/api/jobs").session(session(2L, AccountRole.CANDIDATE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].communicated").value(false))
                .andExpect(jsonPath("$.data[0].conversationId").value(nullValue()))
                .andExpect(jsonPath("$.data[1].communicated").value(false));
        mvc.perform(get("/api/jobs").session(session(3L, AccountRole.CANDIDATE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].communicated").value(true))
                .andExpect(jsonPath("$.data[0].conversationId").value(77))
                .andExpect(jsonPath("$.data[1].communicated").value(false));

        mvc.perform(get("/api/jobs/10").session(session(3L, AccountRole.CANDIDATE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.communicated").value(true))
                .andExpect(jsonPath("$.data.conversationId").value(77));
        verify(conversations).findConversationIdsByJob(2L, List.of(10L, 11L));
        verify(conversations).findConversationIdsByJob(3L, List.of(10L, 11L));
    }

    @Test
    void resumePlazaOnlyMarksCandidatesCommunicatedByTheSignedInHr() throws Exception {
        when(resumes.searchForHr(null, null)).thenReturn(List.of(resume(20L), resume(21L)));
        when(resumes.getPublicForHr(20L)).thenReturn(resume(20L));
        // 求职者 20 只被 HR B 沟通过，HR A 看不到任何记录。
        when(conversations.findByHrAndCandidates(5L, List.of(20L, 21L))).thenReturn(Map.of());
        when(conversations.findByHrAndCandidates(6L, List.of(20L, 21L)))
                .thenReturn(Map.of(20L, Map.of(10L, new ConversationBrief(88L, "ACTIVE"))));

        mvc.perform(get("/api/hr/resumes").session(session(5L, AccountRole.HR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].communicated").value(false))
                .andExpect(jsonPath("$.data[0].communicatedJobIds").isEmpty())
                .andExpect(jsonPath("$.data[1].communicated").value(false));
        mvc.perform(get("/api/hr/resumes").session(session(6L, AccountRole.HR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].communicated").value(true))
                .andExpect(jsonPath("$.data[0].communicatedJobIds[0]").value(10))
                .andExpect(jsonPath("$.data[1].communicated").value(false));

        mvc.perform(get("/api/hr/resumes/20").session(session(5L, AccountRole.HR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.communicated").value(false))
                .andExpect(jsonPath("$.data.communicatedJobIds").isEmpty());
        verify(conversations).findByHrAndCandidates(5L, List.of(20L, 21L));
        verify(conversations).findByHrAndCandidates(6L, List.of(20L, 21L));
    }

    @Test
    void anonymousPlazaRequestIsRejectedBeforeQueryingConversations() throws Exception {
        mvc.perform(get("/api/jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/hr/resumes")).andExpect(status().isUnauthorized());
        verifyNoInteractions(conversations);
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
        return session;
    }

    private static JobView job(Long id) {
        return new JobView(id, "Java 后端实习", EmploymentType.INTERNSHIP, "杭州", true, null, null,
                ExperienceLevel.ONE_TO_THREE_YEARS, EducationLevel.BACHELOR, List.of("Spring"),
                "岗位描述", "HR", JobStatus.PUBLISHED, null, null);
    }

    private static OnlineResumeView resume(Long candidateAccountId) {
        return new OnlineResumeView(candidateAccountId, candidateAccountId, "昵称", null, "姓名", null, null,
                List.of("Java 开发"), List.of("Spring"), List.of(), List.of(), List.of(), true, null);
    }
}
