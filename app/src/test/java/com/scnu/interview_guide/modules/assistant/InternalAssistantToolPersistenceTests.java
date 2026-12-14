package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.assistant.entity.AssistantSessionEntity;
import com.scnu.interview_guide.modules.assistant.entity.AssistantTurnEntity;
import com.scnu.interview_guide.modules.assistant.mapper.AssistantSessionMapper;
import com.scnu.interview_guide.modules.assistant.mapper.AssistantTurnMapper;
import com.scnu.interview_guide.modules.assistant.service.InternalAssistantToolService;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.interview.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.embedding.enabled=true",
        "app.auth.shared-workspace-enabled=false",
        "app.storage.access-key=test-access",
        "app.storage.secret-key=test-secret"
})
@Transactional
class InternalAssistantToolPersistenceTests {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private HireUJobService jobs;
    @Autowired private InterviewPersistenceService interviews;
    @Autowired private ResumePersistenceService resumes;
    @Autowired private AssistantSessionMapper sessions;
    @Autowired private AssistantTurnMapper turns;
    @Autowired private InternalAssistantToolService assistantTools;

    @Test
    void postgresFiltersOutNewerIneligibleJobsBeforeApplyingLimit() {
        long active = account("phase1-active", "HR", true);
        long disabled = account("phase1-disabled", "HR", false);
        long wrongRole = account("phase1-candidate", "CANDIDATE", true);
        LocalDateTime now = LocalDateTime.now();
        long match = job(active, "杭州西湖区", "INTERNSHIP", "PUBLISHED", now.minusDays(2), null);
        job(active, "杭州", "FULL_TIME", "PUBLISHED", now, null);
        job(active, "上海", "INTERNSHIP", "PUBLISHED", now, null);
        job(active, "杭州", "INTERNSHIP", "CLOSED", now, null);
        job(active, "杭州", "INTERNSHIP", "CLOSED", now, now);
        job(disabled, "杭州", "INTERNSHIP", "PUBLISHED", now, null);
        job(wrongRole, "杭州", "INTERNSHIP", "PUBLISHED", now, null);

        assertThat(jobs.searchPublished("phase1-spring", "phase1-spring", "杭州", EmploymentType.INTERNSHIP, 1))
                .extracting(JobView::id).containsExactly(match);
    }

    @Test
    void onlineResumeInterviewPersistsOwnerEvenWithoutAFileResume() {
        long owner = account("phase1-owner", "CANDIDATE", true);
        long other = account("phase1-other", "CANDIDATE", true);
        var request = new CreateInterviewRequest("在线简历快照", 6, null, false, "system-design",
                "mid", null, null, "phase1-scope", true);
        var created = interviews.create(owner, request, request.resumeText(), List.of());

        assertThat(interviews.require(created.getSessionId()).getAccountId()).isEqualTo(owner);
        interviews.requireAccessible(created.getSessionId(), owner);
        assertThatThrownBy(() -> interviews.requireAccessible(created.getSessionId(), other))
                .isInstanceOf(BusinessException.class);
        assertThat(interviews.listVisibleTo(other)).extracting(InterviewSessionEntity::getSessionId)
                .doesNotContain(created.getSessionId());
        assertThat(assistantTools.interviewReviews(other, 5)).extracting("sessionId")
                .doesNotContain(created.getSessionId());
        var legacyWithoutOwner = interviews.create(null, new CreateInterviewRequest("legacy", 3, null, false,
                "system-design", "mid", null, null, null, true), "", List.of());
        assertThat(interviews.listVisibleTo(other)).extracting(InterviewSessionEntity::getSessionId)
                .doesNotContain(legacyWithoutOwner.getSessionId());
        assertThat(assistantTools.interviewReviews(other, 5)).extracting("sessionId")
                .doesNotContain(legacyWithoutOwner.getSessionId());
        var legacy = interviews.create(owner, new CreateInterviewRequest("",
                6, null, false, "system-design", "mid", null, null, null), "", List.of());
        // 新规则：登录求职者创建的会话一律写入归属，其他求职者同样无法访问。
        assertThat(interviews.require(legacy.getSessionId()).getAccountId()).isEqualTo(owner);
        interviews.requireAccessible(legacy.getSessionId(), owner);
        assertThatThrownBy(() -> interviews.requireAccessible(legacy.getSessionId(), other))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void flywayColumnsRoundTripAndExistingTurnWritersUseGeneralChatDefault() {
        long accountId = account("phase1-assistant", "CANDIDATE", true);
        var session = new AssistantSessionEntity();
        session.setAccountId(accountId);
        session.setTitle("助手测试");
        session.setPendingInterruptJson("{}");
        assertThat(sessions.insert(session)).isEqualTo(1);
        assertThat(sessions.selectById(session.getId()).getPendingInterruptJson()).isEqualTo("{}");

        var turn = new AssistantTurnEntity();
        turn.setSessionId(session.getId());
        turn.setTurnNumber(1);
        turn.setQuestion("测试提问");
        turn.setAnswer("测试回答");
        turn.setCardsJson("[]");
        assertThat(turns.insert(turn)).isEqualTo(1);
        var stored = turns.selectById(turn.getId());
        assertThat(stored.getIntent()).isEqualTo("GENERAL_CHAT");
        assertThat(stored.getCardsJson()).isEqualTo("[]");
    }

    @Test
    void retrievesOnlyLatestFileFromTheRequestedAccount() {
        long owner = account("phase1-file-owner", "CANDIDATE", true);
        long other = account("phase1-file-other", "CANDIDATE", true);
        LocalDateTime now = LocalDateTime.now();
        upload(owner, "older.pdf", "resume/older", now.minusDays(1));
        upload(owner, "same-time.pdf", "resume/same-time", now);
        long latest = upload(owner, "latest.pdf", "resume/latest", now);
        upload(owner, "no-file.pdf", null, now.plusDays(1));
        upload(other, "other.pdf", "resume/other", now.plusDays(1));

        var file = resumes.findLatestFile(owner).orElseThrow();
        assertThat(file.getId()).isEqualTo(latest);
        assertThat(file.getOriginalFilename()).isEqualTo("latest.pdf");
        assertThat(file.getResumeText()).isNull();
    }

    @Test
    void assistantResumeReportsAreLimitedToTheRequestedAccountAndNeverExposeResumeText() {
        long owner = account("phase1-report-owner", "CANDIDATE", true);
        long other = account("phase1-report-other", "CANDIDATE", true);
        LocalDateTime now = LocalDateTime.now();
        long older = upload(owner, "older-report.pdf", "resume/older-report", now.minusDays(1));
        long latest = upload(owner, "latest-report.pdf", "resume/latest-report", now);
        long foreign = upload(other, "foreign-report.pdf", "resume/foreign-report", now.plusDays(1));
        addResumeAnalysis(older, 60);
        addResumeAnalysis(latest, 88);
        addResumeAnalysis(foreign, 99);

        var reports = assistantTools.resumeAnalyses(owner, 99);

        assertThat(reports).hasSize(2)
                .extracting("resumeId").containsExactly(latest, older);
        assertThat(reports.getFirst().overallScore()).isEqualTo(88);
        assertThat(reports.toString()).doesNotContain("foreign-report.pdf", "测试简历正文", "resumeText");
        assertThat(assistantTools.resumeAnalyses(owner, 0)).hasSize(1);
    }

    private long account(String username, String role, boolean enabled) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_accounts (username, password_hash, nickname, role, enabled)
                VALUES (?, 'test-only', ?, ?, ?) RETURNING id
                """, Long.class, username, username, role, enabled);
    }

    private long job(long hr, String city, String type, String status, LocalDateTime created, LocalDateTime deleted) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_jobs (hr_account_id, title, employment_type, city, salary_negotiable,
                    experience_level, education_level, skill_tags, description, status, created_at, deleted_at)
                VALUES (?, '后端岗位', ?, ?, TRUE, 'UNLIMITED', 'UNLIMITED', '["phase1-spring"]', '岗位说明', ?, ?, ?) RETURNING id
                """, Long.class, hr, type, city, status, created, deleted);
    }

    private long upload(long owner, String filename, String fileKey, LocalDateTime uploadedAt) {
        return jdbc.queryForObject("""
                INSERT INTO resumes (account_id, file_hash, original_filename, storage_key, uploaded_at, resume_text)
                VALUES (?, ?, ?, ?, ?, '测试简历正文') RETURNING id
                """, Long.class, owner, filename, filename, fileKey, uploadedAt);
    }

    private void addResumeAnalysis(long resumeId, int score) {
        jdbc.update("""
                INSERT INTO resume_analyses (resume_id, overall_score, content_score, structure_score,
                    skill_match_score, expression_score, project_score, summary, strengths_json,
                    suggestions_json, analyzed_at)
                VALUES (?, ?, 10, 10, 10, 10, 10, '测试摘要', '[\"有条理\"]', '[\"补充成果\"]', CURRENT_TIMESTAMP)
                """, resumeId, score);
    }
}
