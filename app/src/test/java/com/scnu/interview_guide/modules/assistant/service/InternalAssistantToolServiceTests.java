package com.scnu.interview_guide.modules.assistant.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewRequest;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import com.scnu.interview_guide.modules.interview.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interview.dto.InterviewSessionDTO;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CategoryDTO;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.SkillDTO;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseListService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InternalAssistantToolServiceTests {
    private static final long ACCOUNT_ID = 2L;
    private static final String REQUEST_ID = "phase1-request";
    private static final SkillDTO JAVA = preset("java-backend", "Java 后端开发", "Java、Spring、MySQL");
    private static final SkillDTO DESIGN = preset("system-design", "系统设计", "系统设计和架构");
    @Mock private HireUJobService jobs;
    @Mock private OnlineResumeService onlineResumes;
    @Mock private ResumePersistenceService resumes;
    @Mock private InterviewSkillService skills;
    @Mock private KnowledgeBaseListService knowledgeBases;
    @Mock private InterviewSessionService interviews;
    @Mock private InterviewPersistenceService persistence;

    private InternalAssistantToolService service;

    @BeforeEach
    void setUp() {
        service = new InternalAssistantToolService(jobs, onlineResumes, resumes, skills,
                knowledgeBases, interviews, persistence, new ObjectMapper());
    }

    @Test
    void usesPublishedJobJdAndPrefersLatestFileWithForceCreate() {
        String description = "负责招聘平台后端服务设计、开发与维护，参与岗位搜索、账号权限和数据库性能优化，并确保日常发布的质量与稳定性。";
        when(jobs.getPublished(10L)).thenReturn(job(description));
        var categories = List.of(new CategoryDTO("java", "Java", "high", null, false));
        when(skills.parseJd(any())).thenReturn(categories);
        when(onlineResumes.findMine(ACCOUNT_ID)).thenReturn(onlineResume());
        var file = new ResumeEntity();
        file.setId(89L);
        file.setOriginalFilename("最新简历.pdf");
        when(resumes.findLatestFile(ACCOUNT_ID)).thenReturn(Optional.of(file));
        when(resumes.requireOwned(ACCOUNT_ID, 89L)).thenReturn(file);
        stubCreation();

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, JAVA.id(), 10L, "忽略手写 JD", "senior", 8, true, REQUEST_ID));

        var create = submittedRequest();
        assertThat(create.skillId()).isEqualTo("custom");
        assertThat(create.jdText()).contains(description, "杭州", "INTERNSHIP", "Spring", "面议").doesNotContain("忽略手写 JD");
        assertThat(create.customCategories()).isEqualTo(categories);
        assertThat(create.resumeId()).isEqualTo(89L);
        assertThat(create.forceCreate()).isTrue();
        assertThat(create.resumeText()).isNull();
        assertThat(create.requestId()).isEqualTo(REQUEST_ID);
        assertThat(response.resumeLabel()).isEqualTo("最新简历.pdf");
        assertThat(response.totalQuestions()).isEqualTo(8);
    }

    @Test
    void usesOnlineResumeWhenNoFileExists() {
        when(onlineResumes.findMine(ACCOUNT_ID)).thenReturn(onlineResume());
        when(skills.getSkill(JAVA.id())).thenReturn(JAVA);
        stubCreation();

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, JAVA.id(), null, null, null, null, true, REQUEST_ID));

        var create = submittedRequest();
        assertThat(create.resumeId()).isNull();
        assertThat(create.forceCreate()).isFalse();
        assertThat(create.resumeText()).contains("Java 开发", "Spring").doesNotContain("真实姓名", "fullName");
        assertThat(create.accountScoped()).isTrue();
        assertThat(response.resumeLabel()).isEqualTo("在线简历");
    }

    @Test
    void matchesClosestPresetForShortJobAndUsesGeneralQuestionsWithoutResumes() {
        when(jobs.getPublished(10L)).thenReturn(job("维护后端服务"));
        when(skills.getAllSkills()).thenReturn(List.of(DESIGN, JAVA));
        when(skills.getSkill(JAVA.id())).thenReturn(JAVA);
        stubCreation();

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, 10L, null, null, null, true, REQUEST_ID));

        var create = submittedRequest();
        assertThat(create.skillId()).isEqualTo(JAVA.id());
        assertThat(create.resumeId()).isNull();
        assertThat(create.resumeText()).isNull();
        assertThat(create.customCategories()).isNull();
        assertThat(response.resumeLabel()).isNull();
        verify(skills, never()).parseJd(any());
    }

    @Test
    void ignoresResumesWhenUseResumeIsFalse() {
        when(onlineResumes.findMine(ACCOUNT_ID)).thenReturn(onlineResume());
        when(skills.getSkill(DESIGN.id())).thenReturn(DESIGN);
        stubCreation();

        service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, null, null, null, null, false, REQUEST_ID));

        assertThat(submittedRequest().resumeText()).isNull();
        verifyNoInteractions(resumes);
    }

    @Test
    void returnsPersistedCardOnRetryWithoutReparsingJob() {
        var existing = storedSession(ACCOUNT_ID, JAVA.id(), "senior", 4);
        when(persistence.findByRequestId(REQUEST_ID)).thenReturn(Optional.of(existing));
        when(skills.getSkill(JAVA.id())).thenReturn(JAVA);

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, 10L, null, null, null, true, REQUEST_ID));

        assertThat(response.sessionId()).isEqualTo("created-session");
        assertThat(response.difficulty()).isEqualTo("senior");
        assertThat(response.totalQuestions()).isEqualTo(4);
        verifyNoInteractions(jobs, interviews, resumes);
    }

    @Test
    void cannotReplayAnotherCandidatesRequest() {
        when(persistence.findByRequestId(REQUEST_ID))
                .thenReturn(Optional.of(storedSession(3L, JAVA.id(), "mid", 4)));

        assertThatThrownBy(() -> service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, null, null, null, null, false, REQUEST_ID)))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(jobs, interviews, resumes);
    }

    private void stubCreation() {
        when(interviews.createSession(eq(ACCOUNT_ID), any())).thenAnswer(invocation -> {
            CreateInterviewRequest request = invocation.getArgument(1);
            var session = storedSession(ACCOUNT_ID, request.skillId(), request.difficulty(), request.questionCount());
            session.setResumeId(request.resumeId());
            session.setResumeText(request.resumeText());
            when(persistence.require(session.getSessionId())).thenReturn(session);
            return new InterviewSessionDTO(session.getSessionId(), session.getResumeText(),
                    session.getTotalQuestions(), 0, List.of(), "CREATED", null, null);
        });
    }

    private CreateInterviewRequest submittedRequest() {
        var request = ArgumentCaptor.forClass(CreateInterviewRequest.class);
        verify(interviews).createSession(eq(ACCOUNT_ID), request.capture());
        return request.getValue();
    }

    private static InterviewSessionEntity storedSession(long accountId, String skillId, String difficulty, int count) {
        var session = new InterviewSessionEntity();
        session.setAccountId(accountId);
        session.setSessionId("created-session");
        session.setSkillId(skillId);
        session.setDifficulty(difficulty);
        session.setTotalQuestions(count);
        return session;
    }

    private static JobView job(String description) {
        return new JobView(10L, "Java 后端实习", EmploymentType.INTERNSHIP, "杭州", true, null, null,
                ExperienceLevel.ONE_TO_THREE_YEARS, EducationLevel.BACHELOR, List.of("Spring"),
                description, "HR", JobStatus.PUBLISHED, null, null);
    }

    private static OnlineResumeView onlineResume() {
        return new OnlineResumeView(1L, ACCOUNT_ID, "昵称", null, "真实姓名", null, null,
                List.of("Java 开发"), List.of("Spring"), List.of(), List.of(), List.of(), false, null);
    }

    private static SkillDTO preset(String id, String name, String description) {
        return new SkillDTO(id, name, description, List.of(), true, null, null, null);
    }
}
