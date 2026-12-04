package com.scnu.interview_guide.modules.hireujob.service;

import com.scnu.interview_guide.modules.assistant.service.HrAssistantToolService;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireujob.dto.JobRequest;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 岗位检索与置空在真实 PostgreSQL 上的行为；同时验证 V31 高频索引确实建立。 */
@SpringBootTest(properties = {
        "app.resume.analysis.enabled=false", "app.interview.evaluation.enabled=false",
        "app.embedding.enabled=true",
        "app.storage.access-key=test-access", "app.storage.secret-key=test-secret"
})
@Transactional
class HireUHotQueryPersistenceTests {

    @Autowired private HireUJobService jobs;
    @Autowired private HrAssistantToolService hrTools;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void editingFixedSalaryToNegotiableClearsBothColumnsWithoutViolatingTheCheckConstraint() {
        long hr = account("hr-salary", "HR");
        Long id = jobs.create(principal(hr), new JobRequest(
                "Java 后端工程师", EmploymentType.FULL_TIME, "杭州", false,
                new BigDecimal("15000"), new BigDecimal("25000"), ExperienceLevel.ONE_TO_THREE_YEARS,
                EducationLevel.BACHELOR, List.of("Java"), "负责后端服务")).id();

        JobView updated = jobs.update(principal(hr), id, new JobRequest(
                "Java 后端工程师", EmploymentType.FULL_TIME, "杭州", true,
                null, null, ExperienceLevel.ONE_TO_THREE_YEARS, EducationLevel.BACHELOR,
                List.of("Java"), "负责后端服务"));

        assertThat(updated.salaryNegotiable()).isTrue();
        // 默认 NOT_NULL 策略会跳过 null 字段，这里必须是数据库里真正的 NULL。
        assertThat(jdbc.queryForObject(
                "SELECT salary_min FROM hireu_jobs WHERE id = ?", BigDecimal.class, id)).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT salary_max FROM hireu_jobs WHERE id = ?", BigDecimal.class, id)).isNull();
    }

    @Test
    void lowercaseKeywordMatchesTitleDescriptionCityAndSkillTags() {
        long hr = account("hr-case", "HR");
        LocalDateTime now = LocalDateTime.now();
        long title = job(hr, "Java 后端工程师", "[]", "负责接口开发", "杭州", now.minusDays(3));
        long description = job(hr, "后端开发", "[]", "需要熟悉 JAVA 并发", "杭州", now.minusDays(2));
        long city = job(hr, "后端开发", "[]", "负责接口开发", "JAVA 市", now.minusDays(1));
        long tag = job(hr, "后端开发", "[\"Java\"]", "负责接口开发", "杭州", now);
        long miss = job(hr, "前端开发", "[\"React\"]", "负责页面开发", "杭州", now);

        assertThat(jobs.searchPublished("java", null)).extracting(JobView::id)
                .containsExactly(tag, city, description, title);
        // 标签精确（忽略大小写）匹配，不做子串匹配。
        assertThat(jobs.searchPublished(null, "JAVA")).extracting(JobView::id).containsExactly(tag);
        assertThat(jobs.searchPublished(null, "jav")).isEmpty();
        assertThat(jobs.searchPublished("java", null)).extracting(JobView::id).doesNotContain(miss);
    }

    @Test
    void wildcardCharactersInKeywordAreTreatedLiterally() {
        long hr = account("hr-wildcard", "HR");
        LocalDateTime now = LocalDateTime.now();
        long percent = job(hr, "100% 远程", "[]", "百分比岗位", "杭州", now.minusDays(2));
        long underscore = job(hr, "下划线岗位", "[]", "a_b 命名", "杭州", now.minusDays(1));
        long other = job(hr, "普通岗位", "[]", "普通描述", "杭州", now);

        // 未转义的 LIKE 会把 % 和 _ 当通配符，从而错误命中所有岗位。
        assertThat(jobs.searchPublished("%", null)).extracting(JobView::id)
                .containsExactly(percent).doesNotContain(other, underscore);
        assertThat(jobs.searchPublished("_", null)).extracting(JobView::id)
                .containsExactly(underscore).doesNotContain(other, percent);
    }

    @Test
    void hrAssistantKeywordMatchesTheCandidateFullName() {
        long hr = account("hr-name", "HR");
        LocalDateTime now = LocalDateTime.now();
        long candidate = account("cand-name", "CANDIDATE");
        jdbc.update("""
                INSERT INTO hireu_candidate_resumes (candidate_account_id, full_name, job_intentions,
                    skill_tags, is_public, created_at, updated_at)
                VALUES (?, '欧阳测试', '["后端开发"]'::jsonb, '["Java"]'::jsonb, TRUE, ?, ?)
                """, candidate, now, now);

        assertThat(hrTools.searchCandidates(hr, "欧阳", null, null, false, 10))
                .extracting(summary -> summary.candidateAccountId())
                .containsExactly(candidate);
        // 简历广场也按姓名命中，两处语义保持一致。
        assertThat(hrTools.searchCandidates(hr, "欧", null, null, false, 10))
                .extracting(summary -> summary.candidateAccountId())
                .containsExactly(candidate);
    }

    @Test
    void hotQueryIndexesFromV31Exist() {
        assertThat(jdbc.queryForList("""
                SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND indexname IN (
                    'idx_hireu_conversations_hr_candidate_job', 'idx_hireu_conversations_job',
                    'idx_hireu_jobs_skill_tags_gin', 'idx_hireu_jobs_published_created',
                    'idx_hireu_candidate_resumes_skill_tags_gin', 'idx_hireu_candidate_resumes_job_intentions_gin',
                    'idx_resumes_account_uploaded', 'idx_knowledge_bases_vector_status_uploaded',
                    'idx_interview_schedule_status_time')
                """, String.class))
                .hasSize(9);
    }

    private AccountPrincipal principal(long accountId) {
        return new AccountPrincipal(accountId, AccountRole.HR, 0);
    }

    private long account(String username, String role) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_accounts (username, password_hash, nickname, role, enabled)
                VALUES (?, 'test-only', ?, ?, TRUE) RETURNING id
                """, Long.class, username, username, role);
    }

    private long job(long hr, String title, String skillTags, String description, String city,
                     LocalDateTime created) {
        return jdbc.queryForObject("""
                INSERT INTO hireu_jobs (hr_account_id, title, employment_type, city, salary_negotiable,
                    experience_level, education_level, skill_tags, description, status, created_at)
                VALUES (?, ?, 'FULL_TIME', ?, TRUE, 'UNLIMITED', 'UNLIMITED', ?::jsonb, ?, ?, ?)
                RETURNING id
                """, Long.class, hr, title, city, skillTags, description, JobStatus.PUBLISHED.name(), created);
    }
}
