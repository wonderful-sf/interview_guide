package com.scnu.interview_guide.modules.assistant.service;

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
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService.CreatedSession;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CategoryDTO;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.SkillDTO;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseListService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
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
    @Mock private InterviewPersistenceService interviewPersistence;
    private InternalAssistantToolService service;
    private CreateInterviewRequest submitted;

    @BeforeEach
    void setUp() {
        service = new InternalAssistantToolService(jobs, onlineResumes, resumes, skills,
                knowledgeBases, interviews, interviewPersistence, new ObjectMapper());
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
        stubCreation(file.getOriginalFilename());

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, JAVA.id(), 10L, "忽略手写 JD", "senior", 8, true, REQUEST_ID, null));

        var create = submitted;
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
        stubCreation(null);

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, JAVA.id(), null, null, null, null, true, REQUEST_ID, null));

        var create = submitted;
        assertThat(create.resumeId()).isNull();
        assertThat(create.forceCreate()).isFalse();
        assertThat(create.resumeText()).contains("Java 开发", "Spring").doesNotContain("真实姓名", "fullName");
        assertThat(create.accountScoped()).isTrue();
        assertThat(response.resumeLabel()).isEqualTo("在线简历");
    }

    @Test
    void matchesClosestPresetForShortJobAndUsesGeneralQuestionsWithoutResumes() {
        when(jobs.getPublished(10L)).thenReturn(job("维护后端服务"));
        when(skills.getAllSkills()).thenReturn(List.of(preset("system-design", "系统设计", null), JAVA));
        when(skills.getSkill(JAVA.id())).thenReturn(JAVA);
        stubCreation(null);

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, 10L, null, null, null, true, REQUEST_ID, null));

        var create = submitted;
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
        stubCreation(null);

        service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, null, null, null, null, false, REQUEST_ID, null));

        assertThat(submitted.resumeText()).isNull();
        verifyNoInteractions(resumes);
    }

    @Test
    void returnsPersistedCardOnRetryWithoutReparsingJob() {
        var existing = storedSession(ACCOUNT_ID, JAVA.id(), "senior", 4);
        when(interviews.createAssistantSession(eq(ACCOUNT_ID), eq(REQUEST_ID), any()))
                .thenReturn(new CreatedSession(existing, null));
        when(skills.getSkill(JAVA.id())).thenReturn(JAVA);

        var response = service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, null, 10L, null, null, null, true, REQUEST_ID, null));

        assertThat(response.sessionId()).isEqualTo("created-session");
        assertThat(response.difficulty()).isEqualTo("senior");
        assertThat(response.totalQuestions()).isEqualTo(4);
        verifyNoInteractions(jobs, resumes);
    }

    @Test
    void explicitPresetWinsOverShortJdAndUsesTheSelectedOnlineResume() {
        when(onlineResumes.findMine(ACCOUNT_ID)).thenReturn(onlineResume());
        when(skills.getSkill(DESIGN.id())).thenReturn(DESIGN);
        stubCreation(null);

        service.createMockInterview(new AssistantMockInterviewRequest(
                ACCOUNT_ID, DESIGN.id(), null, "Java 后端开发", null, null, true, REQUEST_ID,
                new AssistantMockInterviewRequest.ResumeSelection(null)));

        assertThat(submitted.skillId()).isEqualTo(DESIGN.id());
        assertThat(submitted.resumeText()).contains("Java 开发");
        verify(skills, never()).getAllSkills();
        verifyNoInteractions(resumes);
    }

    @Test
    void resumeAnalysisSummaryIsAccountScopedBoundedAndOmitsResumeBody() {
        var resume = new ResumeEntity();
        resume.setId(801L);
        resume.setAccountId(ACCOUNT_ID);
        resume.setOriginalFilename("candidate.pdf");
        resume.setAnalyzeStatus("COMPLETED");
        resume.setResumeText("私人手机号 13800138000");
        var analysis = new com.scnu.interview_guide.modules.resume.entity.ResumeAnalysisEntity();
        analysis.setResumeId(801L);
        analysis.setOverallScore(82);
        analysis.setContentScore(13);
        analysis.setStructureScore(12);
        analysis.setSkillMatchScore(17);
        analysis.setExpressionScore(8);
        analysis.setProjectScore(32);
        analysis.setSummary("摘要".repeat(300));
        analysis.setStrengthsJson("[\"优势\",\"项目经验\"]");
        analysis.setSuggestionsJson("""
                [{"category":"项目","priority":"高","issue":"缺少量化成果","recommendation":"补充指标"},
                 {"category":"技能","priority":"中","issue":"技能描述较泛","recommendation":"补足技术细节"},
                 "增加项目部署规模"]
                """);
        when(resumes.findRecentFileResumes(ACCOUNT_ID, 5)).thenReturn(List.of(resume));
        when(resumes.getLatestAnalysis(801L)).thenReturn(Optional.of(analysis));

        var result = service.resumeAnalyses(ACCOUNT_ID, 99);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().resumeId()).isEqualTo(801L);
        assertThat(result.getFirst().overallScore()).isEqualTo(82);
        assertThat(result.getFirst().summary()).hasSize(500);
        assertThat(result.getFirst().suggestions()).containsExactly(
                "[高][项目] 缺少量化成果 -> 补充指标",
                "[中][技能] 技能描述较泛 -> 补足技术细节",
                "增加项目部署规模");
        assertThat(result.toString()).doesNotContain("13800138000", "私人手机号", "resumeText");
        verify(resumes).findRecentFileResumes(ACCOUNT_ID, 5);
        verify(resumes).getLatestAnalysis(801L);
    }

    @Test
    void interviewReviewUsesVisibleAccountHistoryAndOnlyReturnsThreeLowScoreSummaries() {
        var session = new InterviewSessionEntity();
        session.setSessionId("review-801");
        session.setAccountId(ACCOUNT_ID);
        session.setSkillId("java-backend");
        session.setDifficulty("mid");
        session.setStatus("EVALUATED");
        session.setEvaluateStatus("COMPLETED");
        session.setOverallScore(58);
        session.setReportJson("""
                {"sessionId":"review-801","totalQuestions":4,"overallScore":58,
                 "categoryScores":[],"questionDetails":[
                   {"questionIndex":1,"question":"题目一","category":"Java","userAnswer":"秘密答案","score":20,"feedback":"需补充原理"},
                   {"questionIndex":2,"question":"题目二","category":"并发","userAnswer":"秘密答案","score":35,"feedback":"需说明边界"},
                   {"questionIndex":3,"question":"题目三","category":"JVM","userAnswer":"秘密答案","score":50,"feedback":"需展开解释"},
                   {"questionIndex":4,"question":"题目四","category":"Spring","userAnswer":"秘密答案","score":59,"feedback":"表达不完整"}],
                 "overallFeedback":"总体反馈","strengths":["优势"],"improvements":["建议"],
                 "referenceAnswers":[{"questionIndex":1,"question":"题目一","referenceAnswer":"不可返回的参考答案","keyPoints":[]}]}
                """);
        when(interviewPersistence.listVisibleTo(ACCOUNT_ID)).thenReturn(List.of(session));
        when(skills.getAllSkills()).thenReturn(List.of(JAVA));

        var result = service.interviewReviews(ACCOUNT_ID, 99);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().skillName()).isEqualTo("Java 后端开发");
        assertThat(result.getFirst().overallScore()).isEqualTo(58);
        assertThat(result.getFirst().lowScoreQuestions()).hasSize(3)
                .extracting("score").containsExactly(20, 35, 50);
        assertThat(result.toString()).doesNotContain("秘密答案", "不可返回的参考答案");
        verify(interviewPersistence).listVisibleTo(ACCOUNT_ID);
    }

    @Test
    void emptyCandidateHistoriesStayEmptyAndKeepTheRequestedAccountScope() {
        when(resumes.findRecentFileResumes(ACCOUNT_ID, 1)).thenReturn(List.of());
        when(interviewPersistence.listVisibleTo(ACCOUNT_ID)).thenReturn(List.of());

        assertThat(service.resumeAnalyses(ACCOUNT_ID, 0)).isEmpty();
        assertThat(service.interviewReviews(ACCOUNT_ID, 0)).isEmpty();

        verify(resumes).findRecentFileResumes(ACCOUNT_ID, 1);
        verify(interviewPersistence).listVisibleTo(ACCOUNT_ID);
        verifyNoInteractions(skills);
    }

    @Test
    void interviewReviewListIsCappedAtTenRows() {
        var sessions = java.util.stream.IntStream.rangeClosed(1, 12)
                .mapToObj(index -> {
                    var session = new InterviewSessionEntity();
                    session.setSessionId("review-" + index);
                    session.setSkillId(JAVA.id());
                    return session;
                }).toList();
        when(interviewPersistence.listVisibleTo(ACCOUNT_ID)).thenReturn(sessions);
        when(skills.getAllSkills()).thenReturn(List.of(JAVA));

        var result = service.interviewReviews(ACCOUNT_ID, 100);

        assertThat(result).hasSize(10);
        assertThat(result.getFirst().sessionId()).isEqualTo("review-1");
        assertThat(result.getLast().sessionId()).isEqualTo("review-10");
        verify(interviewPersistence).listVisibleTo(ACCOUNT_ID);
    }

    private void stubCreation(String filename) {
        when(interviews.createAssistantSession(eq(ACCOUNT_ID), eq(REQUEST_ID), any())).thenAnswer(invocation -> {
            Supplier<CreateInterviewRequest> prepare = invocation.getArgument(2);
            CreateInterviewRequest request = prepare.get();
            submitted = request;
            var session = storedSession(ACCOUNT_ID, request.skillId(), request.difficulty(), request.questionCount());
            session.setResumeId(request.resumeId());
            session.setResumeText(request.resumeText());
            return new CreatedSession(session, filename);
        });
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
