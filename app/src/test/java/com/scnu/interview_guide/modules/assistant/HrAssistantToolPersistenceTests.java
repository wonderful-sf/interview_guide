package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.assistant.dto.AssistantCandidateSummary;
import com.scnu.interview_guide.modules.assistant.service.HrAssistantToolService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** HR 助手工具在真实 PostgreSQL 上验证过滤顺序、粗排、隔离与事务行为。 */
@SpringBootTest(properties = {
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.embedding.enabled=true",
        "app.storage.access-key=test-access",
        "app.storage.secret-key=test-secret"
})
@Transactional
class HrAssistantToolPersistenceTests {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private HrAssistantToolService hrTools;
    @Autowired private HireUConversationService conversations;
    @Autowired private HireUJobService jobs;
    @Autowired private ObjectMapper json;

    @Test
    void ineligibleCandidatesAreFilteredBeforeTheLimitAndTagsScoreCaseInsensitively() {
        long hr = account("hr-score", "HR", true);
        LocalDateTime now = LocalDateTime.now();
        long twoHits = account("cand-two-hits", "CANDIDATE", true);
        resume(twoHits, "两命中", "[\"后端开发\"]", "[\"java\",\"SPRING\"]", true, now.minusDays(2));
        long oneHit = account("cand-one-hit", "CANDIDATE", true);
        resume(oneHit, "一命中", "[\"后端开发\"]", "[\"Java\"]", true, now);

        // 以下候选人都命中两个标签且更新时间最新，但必须在 SQL LIMIT 之前被排除。
        long hidden = account("cand-hidden", "CANDIDATE", true);
        resume(hidden, "未公开", "[\"后端开发\"]", "[\"Java\",\"Spring\"]", false, now.plusDays(1));
        long disabled = account("cand-disabled", "CANDIDATE", false);
        resume(disabled, "已停用", "[\"后端开发\"]", "[\"Java\",\"Spring\"]", true, now.plusDays(1));
        long noIntention = account("cand-no-intention", "CANDIDATE", true);
        resume(noIntention, "无意向", "[]", "[\"Java\",\"Spring\"]", true, now.plusDays(1));
        long wrongRole = account("cand-wrong-role", "HR", true);
        resume(wrongRole, "角色不符", "[\"后端开发\"]", "[\"Java\",\"Spring\"]", true, now.plusDays(1));

        assertThat(hrTools.searchCandidates(hr, null, List.of("Java", "Spring"), null, false, 1))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactly(twoHits);
        assertThat(hrTools.searchCandidates(hr, null, List.of("Java", "Spring"), null, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactly(twoHits, oneHit);
        // 不传标签时没有命中数可排，只按更新时间倒序。
        assertThat(hrTools.searchCandidates(hr, null, null, null, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactly(oneHit, twoHits);
    }

    @Test
    void keywordMatchesIntentionsSkillsAndBothExperienceColumns() {
        long hr = account("hr-keyword", "HR", true);
        LocalDateTime now = LocalDateTime.now();
        long byIntention = account("cand-kw-intention", "CANDIDATE", true);
        resume(byIntention, "意向命中", "[\"Go 后端工程师\"]", "[]", true, now.minusDays(3));
        long bySkill = account("cand-kw-skill", "CANDIDATE", true);
        resume(bySkill, "技能命中", "[\"后端开发\"]", "[\"GOLANG\"]", true, now.minusDays(2));
        long byWork = account("cand-kw-work", "CANDIDATE", true);
        resume(byWork, "工作命中", "[\"后端开发\"]", "[]", true, now.minusDays(1));
        jdbc.update("UPDATE hireu_candidate_resumes SET work_experiences = ?::jsonb "
                + "WHERE candidate_account_id = ?", """
                [{"company":"云原生科技","position":"后端工程师","startDate":null,"endDate":null,
                  "current":true,"description":"主导 golang 微服务改造"}]""", byWork);
        long byProject = account("cand-kw-project", "CANDIDATE", true);
        resume(byProject, "项目命中", "[\"后端开发\"]", "[]", true, now);
        jdbc.update("UPDATE hireu_candidate_resumes SET project_experiences = ?::jsonb "
                + "WHERE candidate_account_id = ?", """
                [{"name":"调度平台","role":"负责人","startDate":null,"endDate":null,
                  "technologies":["Go"],"description":"使用 Go 编写调度器"}]""", byProject);
        long miss = account("cand-kw-miss", "CANDIDATE", true);
        resume(miss, "未命中", "[\"前端开发\"]", "[\"React\"]", true, now);

        assertThat(hrTools.searchCandidates(hr, "go", null, null, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(byIntention, bySkill, byWork, byProject);
    }

    @Test
    void explicitSkillTagsRequireAMatchWhileJobDerivedTagsStaySoft() {
        long hr = account("hr-explicit-tags", "HR", true);
        LocalDateTime now = LocalDateTime.now();
        long bySkill = account("cand-tag-skill", "CANDIDATE", true);
        resume(bySkill, "标签命中", "[\"后端开发\"]", "[\"Java\"]", true, now);
        long byExperience = account("cand-tag-experience", "CANDIDATE", true);
        resume(byExperience, "经历命中", "[\"后端开发\"]", "[]", true, now);
        jdbc.update("UPDATE hireu_candidate_resumes SET work_experiences = ?::jsonb "
                + "WHERE candidate_account_id = ?", """
                [{"company":"云原生科技","position":"后端工程师","startDate":null,"endDate":null,
                  "current":true,"description":"主导 JAVA 微服务改造"}]""", byExperience);
        // 更新时间最新但没有任何标签命中，显式标签筛选时必须被排除。
        long miss = account("cand-tag-miss", "CANDIDATE", true);
        resume(miss, "标签未命中", "[\"前端开发\"]", "[\"React\"]", true, now.plusDays(1));
        long jobId = job(hr, "Java 后端", "[\"Java\"]", "PUBLISHED", now);

        assertThat(hrTools.searchCandidates(hr, null, List.of("Java"), null, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(bySkill, byExperience);
        // 岗位自带标签只做软排序，不作为硬筛选条件。
        assertThat(hrTools.searchCandidates(hr, null, null, jobId, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(bySkill, byExperience, miss);
        // 空白标签等价于未指定。
        assertThat(hrTools.searchCandidates(hr, null, List.of("  ", ""), null, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(bySkill, byExperience, miss);
    }

    @Test
    void anotherHrJobIdIsRejectedOnSearchAndDetail() {
        long owner = account("hr-job-owner", "HR", true);
        long other = account("hr-job-other", "HR", true);
        long candidate = account("cand-job-isolation", "CANDIDATE", true);
        resume(candidate, "求职者", "[\"后端开发\"]", "[\"Java\"]", true, LocalDateTime.now());
        long foreignJob = job(other, "他人岗位", "[\"Java\"]", "PUBLISHED", LocalDateTime.now());

        // 岗位归属他人：owner 传入 other 的岗位必须拒绝。
        assertThatThrownBy(() -> hrTools.searchCandidates(owner, null, null, foreignJob, false, 10))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请选择自己发布的岗位");
        assertThatThrownBy(() -> hrTools.candidate(owner, candidate, foreignJob))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请选择自己发布的岗位");
        assertThatThrownBy(() -> hrTools.searchCandidates(owner, null, null, 999999L, false, 10))
                .isInstanceOf(BusinessException.class)
                .hasMessage("岗位不存在");
    }

    @Test
    void excludeCommunicatedUsesOnlyThisHrAndTheRequestedJob() {
        long hr = account("hr-exclude", "HR", true);
        long otherHr = account("hr-exclude-other", "HR", true);
        LocalDateTime now = LocalDateTime.now();
        long contactedHere = account("cand-contacted-here", "CANDIDATE", true);
        resume(contactedHere, "本 HR 已沟通", "[\"后端开发\"]", "[\"Java\"]", true, now.minusDays(2));
        long contactedElsewhere = account("cand-contacted-elsewhere", "CANDIDATE", true);
        resume(contactedElsewhere, "他 HR 已沟通", "[\"后端开发\"]", "[\"Java\"]", true, now.minusDays(1));
        long fresh = account("cand-fresh", "CANDIDATE", true);
        resume(fresh, "未沟通", "[\"后端开发\"]", "[\"Java\"]", true, now);

        long ownJob = job(hr, "本 HR 岗位", "[\"Java\"]", "PUBLISHED", now);
        long otherJob = job(hr, "本 HR 另一个岗位", "[\"Go\"]", "PUBLISHED", now);
        long foreignJob = job(otherHr, "他人岗位", "[\"Java\"]", "PUBLISHED", now);
        conversation(contactedHere, hr, ownJob);
        conversation(contactedElsewhere, otherHr, foreignJob);

        assertThat(hrTools.searchCandidates(hr, null, null, null, false, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(contactedHere, contactedElsewhere, fresh);
        // 未传 jobId 时排除该 HR 任意岗位已沟通过的候选人。
        assertThat(hrTools.searchCandidates(hr, null, null, null, true, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(contactedElsewhere, fresh);
        // 传 jobId 时只按该岗位排除，其他 HR 的沟通记录不影响结果。
        assertThat(hrTools.searchCandidates(hr, null, null, otherJob, true, 20))
                .extracting(AssistantCandidateSummary::candidateAccountId)
                .containsExactlyInAnyOrder(contactedHere, contactedElsewhere, fresh);
    }

    @Test
    void candidateSummaryCarriesConversationStateWithoutAnyContactField() {
        long hr = account("hr-summary", "HR", true);
        long candidate = account("cand-summary", "CANDIDATE", true);
        jdbc.update("UPDATE hireu_accounts SET phone = ?, wechat = ? WHERE id = ?",
                "13800000000", "private-wechat", candidate);
        resume(candidate, "小帆", "[\"后端开发\"]", "[\"Java\"]", true, LocalDateTime.now());
        long jobId = job(hr, "Java 后端", "[\"Java\"]", "PUBLISHED", LocalDateTime.now());
        long conversationId = conversation(candidate, hr, jobId);

        var detail = hrTools.candidate(hr, candidate, jobId);
        assertThat(detail.displayName()).isEqualTo("小帆");
        assertThat(detail.communicated()).isTrue();
        assertThat(detail.communicatedJobIds()).containsExactly(jobId);
        assertThat(detail.existingConversationId()).isEqualTo(conversationId);
        assertThat(detail.existingConversationStatus()).isEqualTo("ACTIVE");

        String body = json.writeValueAsString(detail);
        assertThat(body).doesNotContain("phone", "wechat", "13800000000", "private-wechat", "passwordHash");

        var listed = hrTools.searchCandidates(hr, null, null, jobId, false, 10).get(0);
        assertThat(json.writeValueAsString(listed)).doesNotContain("phone", "wechat", "13800000000");
        assertThat(listed.existingConversationId()).isEqualTo(conversationId);
    }

    @Test
    void hrContextOnlyReturnsOwnPublishedJobsWithTruncatedDescription() {
        long hr = account("hr-context", "HR", true);
        long other = account("hr-context-other", "HR", true);
        LocalDateTime now = LocalDateTime.now();
        String longDescription = "岗位职责说明".repeat(120);
        long mine = job(hr, "我的已发布岗位", "[\"Java\"]", "PUBLISHED", now);
        jdbc.update("UPDATE hireu_jobs SET description = ? WHERE id = ?", longDescription, mine);
        job(hr, "我的已关闭岗位", "[\"Java\"]", "CLOSED", now);
        job(other, "他人的岗位", "[\"Java\"]", "PUBLISHED", now);

        var context = hrTools.context(hr);

        assertThat(context).hasSize(1);
        assertThat(context.get(0).id()).isEqualTo(mine);
        assertThat(context.get(0).description()).hasSize(500);
        assertThatThrownBy(() -> hrTools.context(account("hr-context-disabled", "HR", false)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("HR 账号不存在");
    }

    @Test
    void customGreetingBecomesTheOnlyGreetingMessage() {
        long hr = account("hr-greeting", "HR", true);
        long candidate = account("cand-greeting", "CANDIDATE", true);
        resume(candidate, "求职者", "[\"后端开发\"]", "[\"Java\"]", true, LocalDateTime.now());
        long jobId = job(hr, "Java 后端", "[\"Java\"]", "PUBLISHED", LocalDateTime.now());
        String greeting = "你好，我们正在招 Java 后端，方便聊聊吗？";

        var started = conversations.startForHr(hr, candidate, jobId, greeting);

        assertThat(started.reused()).isFalse();
        assertThat(started.status()).isEqualTo("ACTIVE");
        // 与搜索和确认卡一致，优先展示简历姓名而不是账号昵称。
        assertThat(started.candidateName()).isEqualTo("求职者");
        assertThat(started.jobTitle()).isEqualTo("Java 后端");
        List<Map<String, Object>> messages = jdbc.queryForList(
                "SELECT message_type, content, sender_account_id FROM hireu_messages "
                        + "WHERE conversation_id = ? ORDER BY id", started.conversationId());
        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).get("message_type")).isEqualTo("GREETING");
        assertThat(messages.get(0).get("content")).isEqualTo(greeting);
        assertThat(messages.get(0).get("sender_account_id")).isEqualTo(hr);
    }

    @Test
    void blankGreetingFallsBackToTheHrDefaultGreeting() {
        long hr = account("hr-blank-greeting", "HR", true);
        long candidate = account("cand-blank-greeting", "CANDIDATE", true);
        resume(candidate, "求职者", "[\"后端开发\"]", "[\"Java\"]", true, LocalDateTime.now());
        long jobId = job(hr, "Java 后端", "[\"Java\"]", "PUBLISHED", LocalDateTime.now());

        var started = conversations.startForHr(hr, candidate, jobId, "   ");

        assertThat(jdbc.queryForObject("SELECT content FROM hireu_messages WHERE conversation_id = ?",
                String.class, started.conversationId()))
                .isEqualTo("你好，我看了你的在线简历，想和你聊聊这个岗位。");
    }

    @Test
    void existingConversationIsReusedWithoutOverwritingOrSendingAnotherMessage() {
        long hr = account("hr-reuse", "HR", true);
        long candidate = account("cand-reuse", "CANDIDATE", true);
        resume(candidate, "求职者", "[\"后端开发\"]", "[\"Java\"]", true, LocalDateTime.now());
        long jobId = job(hr, "Java 后端", "[\"Java\"]", "PUBLISHED", LocalDateTime.now());
        var first = conversations.startForHr(hr, candidate, jobId, "第一条招呼语");

        var again = conversations.startForHr(hr, candidate, jobId, "换一个招呼语");

        assertThat(again.reused()).isTrue();
        assertThat(again.conversationId()).isEqualTo(first.conversationId());
        assertThat(again.status()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hireu_messages WHERE conversation_id = ?",
                Integer.class, first.conversationId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT content FROM hireu_messages WHERE conversation_id = ?",
                String.class, first.conversationId())).isEqualTo("第一条招呼语");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hireu_conversations", Integer.class)).isEqualTo(1);
    }

    @Test
    void closedResumeForeignJobAndClosedJobAreRejected() {
        long hr = account("hr-reject", "HR", true);
        long other = account("hr-reject-other", "HR", true);
        LocalDateTime now = LocalDateTime.now();
        long candidate = account("cand-reject", "CANDIDATE", true);
        resume(candidate, "求职者", "[\"后端开发\"]", "[\"Java\"]", true, now);
        long hidden = account("cand-reject-hidden", "CANDIDATE", true);
        resume(hidden, "关闭公开", "[\"后端开发\"]", "[\"Java\"]", false, now);
        long ownJob = job(hr, "Java 后端", "[\"Java\"]", "PUBLISHED", now);
        long closedJob = job(hr, "已关闭岗位", "[\"Java\"]", "CLOSED", now);
        long foreignJob = job(other, "他人岗位", "[\"Java\"]", "PUBLISHED", now);

        assertThatThrownBy(() -> conversations.startForHr(hr, hidden, ownJob, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("在线简历不存在或未公开");
        assertThatThrownBy(() -> conversations.startForHr(hr, candidate, foreignJob, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请选择自己发布的岗位");
        assertThatThrownBy(() -> conversations.startForHr(hr, candidate, closedJob, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("岗位不存在或已关闭");
        assertThatThrownBy(() -> conversations.startForHr(hr, account("cand-reject-disabled", "CANDIDATE", false),
                ownJob, null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("账号不可用");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hireu_conversations", Integer.class)).isZero();
    }

    @Test
    void jobSearchExcludesThisCandidateCommunicatedJobsBeforeApplyingTheLimit() {
        long hr = account("hr-job-search", "HR", true);
        long candidate = account("cand-job-search", "CANDIDATE", true);
        long other = account("cand-job-search-other", "CANDIDATE", true);
        LocalDateTime now = LocalDateTime.now();
        long othersCommunicated = job(hr, "他人已沟通", "[\"Java\"]", "PUBLISHED", now.minusDays(2));
        long untouched = job(hr, "未沟通", "[\"Java\"]", "PUBLISHED", now.minusDays(1));
        long mineCommunicated = job(hr, "我已沟通", "[\"Java\"]", "PUBLISHED", now);
        conversation(candidate, hr, mineCommunicated);
        conversation(other, hr, othersCommunicated);

        // 最新岗位正是当前求职者已沟通过的，未排除时会被 LIMIT 截断选中。
        assertThat(jobs.searchPublished(null, null, null, null, 1, candidate, false))
                .extracting(JobView::id).containsExactly(mineCommunicated);
        // 排除必须发生在 LIMIT 之前，否则先截断再过滤只会得到空结果。
        assertThat(jobs.searchPublished(null, null, null, null, 1, candidate, true))
                .extracting(JobView::id).containsExactly(untouched);
        // 其他求职者的沟通记录不影响当前求职者。
        assertThat(jobs.searchPublished(null, null, null, null, 2, candidate, true))
                .extracting(JobView::id).containsExactly(untouched, othersCommunicated);
        // 未传求职者时不做任何排除。
        assertThat(jobs.searchPublished(null, null, null, null, 1, null, true))
                .extracting(JobView::id).containsExactly(mineCommunicated);
        assertThat(conversations.findConversationIdsByJob(candidate,
                List.of(mineCommunicated, othersCommunicated, untouched)))
                .containsExactly(Map.entry(mineCommunicated, jdbc.queryForObject(
                        "SELECT id FROM hireu_conversations WHERE candidate_account_id = ?", Long.class, candidate)));
    }

    private long account(String username, String role, boolean enabled) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_accounts (username, password_hash, nickname, role, enabled)
                VALUES (?, 'test-only', ?, ?, ?) RETURNING id
                """, Long.class, username, username, role, enabled);
    }

    private long job(long hr, String title, String skillTags, String status, LocalDateTime created) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_jobs (hr_account_id, title, employment_type, city, salary_negotiable,
                    experience_level, education_level, skill_tags, description, status, created_at)
                VALUES (?, ?, 'FULL_TIME', '杭州', TRUE, 'UNLIMITED', 'UNLIMITED', ?::jsonb, '岗位说明', ?, ?)
                RETURNING id
                """, Long.class, hr, title, skillTags, status, created);
    }

    private long resume(long candidate, String fullName, String intentions, String skillTags,
                        boolean isPublic, LocalDateTime updated) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_candidate_resumes (candidate_account_id, full_name, job_intentions, skill_tags,
                    is_public, created_at, updated_at)
                VALUES (?, ?, ?::jsonb, ?::jsonb, ?, ?, ?) RETURNING id
                """, Long.class, candidate, fullName, intentions, skillTags, isPublic, updated, updated);
    }

    private long conversation(long candidate, long hr, long jobId) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_conversations (candidate_account_id, hr_account_id, job_id)
                VALUES (?, ?, ?) RETURNING id
                """, Long.class, candidate, hr, jobId);
    }
}
