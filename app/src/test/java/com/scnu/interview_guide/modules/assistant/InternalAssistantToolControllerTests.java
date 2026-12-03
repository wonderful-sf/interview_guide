package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.config.JacksonConfig;
import com.scnu.interview_guide.modules.assistant.service.InternalAssistantToolService;
import com.scnu.interview_guide.modules.auth.config.AuthConfig;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.service.AccountService;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.hireuresume.entity.OnlineResumeEntity;
import com.scnu.interview_guide.modules.hireuresume.mapper.OnlineResumeMapper;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import com.scnu.interview_guide.modules.interview.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService.CreatedSession;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.SkillDTO;
import com.scnu.interview_guide.modules.knowledgebase.dto.KnowledgeBaseListItemDTO;
import com.scnu.interview_guide.modules.knowledgebase.entity.KnowledgeBaseEntity;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseListService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InternalAssistantToolController.class)
@Import({AuthConfig.class, JacksonConfig.class, InternalAssistantToolService.class, OnlineResumeService.class})
@EnableWebSecurity
class InternalAssistantToolControllerTests {
    private static final String TOOLS = "/internal/v1/assistant-tools";

    @Autowired private MockMvc mvc;
    @MockitoBean private AccountMapper accounts;
    @MockitoBean private AccountService accountService;
    @MockitoBean private HireUJobService jobs;
    @MockitoBean private OnlineResumeMapper onlineResumes;
    @MockitoBean private ResumePersistenceService resumes;
    @MockitoBean private InterviewSkillService skills;
    @MockitoBean private KnowledgeBaseListService knowledgeBases;
    @MockitoBean private InterviewSessionService interviews;

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1",
            "10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.2.3"})
    void acceptsLoopbackAndPrivatePeers(String address) throws Exception {
        mvc.perform(get(TOOLS + "/jobs").with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        verify(jobs).searchPublished(null, null, null, null, 10);
    }

    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.7", "172.15.255.254", "172.32.0.1", "192.169.0.1", "2001:db8::2"})
    void deniesNonPrivatePeersEvenWhenForwardingHeadersClaimLoopback(String address) throws Exception {
        mvc.perform(get(TOOLS + "/jobs")
                        .header("X-Forwarded-For", "127.0.0.1")
                        .header("Forwarded", "for=127.0.0.1").with(request -> {
                            request.setRemoteAddr(address);
                            return request;
                        }))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(jobs);
    }

    @Test
    void forwardsJobSearchFilters() throws Exception {
        String description = "岗位完整描述".repeat(90);
        var job = new JobView(10L, "Java 后端实习", EmploymentType.INTERNSHIP, "杭州", true, null, null,
                ExperienceLevel.ONE_TO_THREE_YEARS, EducationLevel.BACHELOR, List.of("Spring"),
                description, "HR", JobStatus.PUBLISHED, null, null);
        when(jobs.searchPublished("Java", "Spring", "杭州", EmploymentType.INTERNSHIP, 20)).thenReturn(List.of(job));
        when(jobs.getPublished(10L)).thenReturn(job);

        mvc.perform(get(TOOLS + "/jobs").param("q", "Java").param("skillTag", "Spring")
                        .param("city", "杭州").param("employmentType", "INTERNSHIP").param("limit", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(10))
                .andExpect(jsonPath("$.data[0].description").value(description.substring(0, 500)))
                .andExpect(jsonPath("$.data[0].experienceLevel").value("ONE_TO_THREE_YEARS"))
                .andExpect(jsonPath("$.data[0].educationLevel").value("BACHELOR"));
        mvc.perform(get(TOOLS + "/jobs/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.description").value(description));
    }

    @Test
    void profileContextProjectsOnlyCareerFieldsFromPrivateOnlineResume() throws Exception {
        candidate();
        var resume = new OnlineResumeEntity();
        resume.setId(8L);
        resume.setFullName("求职者真实姓名");
        resume.setJobIntentions("[\"Java 开发\"]");
        resume.setSkillTags("[\"Spring\"]");
        when(onlineResumes.selectOne(any())).thenReturn(resume);
        var file = new ResumeEntity();
        file.setId(9L);
        file.setOriginalFilename("candidate.pdf");
        file.setResumeText("附件正文");
        when(resumes.findLatestFile(2L)).thenReturn(Optional.of(file));
        when(skills.getAllSkills()).thenReturn(List.of(preset()));
        var kb = new KnowledgeBaseEntity();
        kb.setId(12L);
        when(knowledgeBases.listKnowledgeBases("COMPLETED", "time")).thenReturn(List.of(KnowledgeBaseListItemDTO.from(kb)));

        mvc.perform(get(TOOLS + "/candidates/2/profile-context"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.onlineResume.jobIntentions[0]").value("Java 开发"))
                .andExpect(jsonPath("$.data.onlineResume.skillTags[0]").value("Spring"))
                .andExpect(jsonPath("$.data.latestUploadedResume.id").value(9))
                .andExpect(jsonPath("$.data.latestUploadedResume.filename").value("candidate.pdf"))
                .andExpect(jsonPath("$.data.presetSkills[0].id").value("system-design"))
                .andExpect(jsonPath("$.data.completedKbIds[0]").value(12))
                .andExpect(jsonPath("$.data.onlineResume.fullName").doesNotHaveJsonPath())
                .andExpect(content().string(not(containsString("phoneNumber"))))
                .andExpect(content().string(not(containsString("wechatId"))))
                .andExpect(content().string(not(containsString("13800000000"))))
                .andExpect(content().string(not(containsString("private-wechat"))))
                .andExpect(content().string(not(containsString("附件正文"))));
        verify(knowledgeBases).listKnowledgeBases("COMPLETED", "time");
    }

    @Test
    void allowsInternalPostWithoutSessionOrCsrfAndAppliesDefaults() throws Exception {
        candidate();
        var stored = new InterviewSessionEntity();
        stored.setAccountId(2L);
        stored.setSessionId("session-one");
        stored.setSkillId("system-design");
        stored.setDifficulty("mid");
        stored.setTotalQuestions(6);
        when(interviews.createAssistantSession(eq(2L), eq("request-one"), any())).thenAnswer(invocation -> {
            Supplier<CreateInterviewRequest> prepare = invocation.getArgument(2);
            var request = prepare.get();
            assertThat(request.accountScoped()).isTrue();
            assertThat(request.questionCount()).isEqualTo(6);
            return new CreatedSession(stored, null);
        });
        when(skills.getSkill("system-design")).thenReturn(preset());

        mvc.perform(post(TOOLS + "/mock-interviews").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":2,\"requestId\":\"request-one\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value("session-one"))
                .andExpect(jsonPath("$.data.skillName").value("系统设计"))
                .andExpect(jsonPath("$.data.difficulty").value("mid"))
                .andExpect(jsonPath("$.data.totalQuestions").value(6));
        verify(interviews).createAssistantSession(eq(2L), eq("request-one"), any());
    }

    @Test
    void rejectsInvalidQuestionCountBeforeCallingTools() throws Exception {
        mvc.perform(post(TOOLS + "/mock-interviews").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":2,\"questionCount\":13}"))
                .andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(interviews, onlineResumes);
    }

    @Test
    void publicPeerCannotCreateInterviewEvenThoughInternalPostSkipsCsrf() throws Exception {
        mvc.perform(post(TOOLS + "/mock-interviews").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":2}").with(request -> {
                            request.setRemoteAddr("203.0.113.7");
                            return request;
                        }))
                .andExpect(status().isForbidden());
        verifyNoInteractions(interviews, onlineResumes);
    }

    private void candidate() {
        var account = new AccountEntity();
        account.setId(2L);
        account.setRole(AccountRole.CANDIDATE);
        account.setEnabled(true);
        account.setPhone("13800000000");
        account.setWechat("private-wechat");
        when(accounts.selectById(2L)).thenReturn(account);
    }

    private static SkillDTO preset() {
        return new SkillDTO("system-design", "系统设计", "系统设计方向", List.of(), true, null, null, null);
    }
}
