package com.scnu.interview_guide.modules.hireujob.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireujob.dto.JobRequest;
import com.scnu.interview_guide.modules.hireujob.entity.HireUJobEntity;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.mapper.HireUJobMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HireUJobServiceTests {
    @Mock HireUJobMapper jobs;
    @Mock AccountMapper accounts;

    private HireUJobService service;

    @BeforeAll
    static void initializeMapperMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "unit-test"),
                HireUJobEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new HireUJobService(jobs, accounts, new ObjectMapper());
    }

    @Test
    void appliesCityEmploymentAndOwnerFiltersBeforeClampedLimit() {
        when(jobs.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<HireUJobEntity> filter = invocation.getArgument(0);
            assertThat(filter.getSqlSegment()).contains("status =", "deleted_at IS NULL",
                    "hireu_accounts WHERE enabled = TRUE AND role = 'HR'", "strpos(lower(city),",
                    "employment_type =", "jsonb_array_elements_text(skill_tags)").endsWith("LIMIT 45");
            // 关键词与标签都转小写后按参数绑定，不会把用户输入当成 LIKE 通配符。
            assertThat(filter.getParamNameValuePairs().values()).contains(
                    "杭", EmploymentType.INTERNSHIP, JobStatus.PUBLISHED, "spring", "java");
            return List.of();
        });

        assertThat(service.searchPublished("Java", "Spring", " 杭 ", EmploymentType.INTERNSHIP, 45)).isEmpty();
    }

    @Test
    void keywordAndTagSearchAreCaseInsensitiveAndWildcardSafe() {
        when(jobs.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<HireUJobEntity> filter = invocation.getArgument(0);
            String sql = filter.getSqlSegment();
            // lower(col) 上做 strpos：小写 java 必须能命中 Java；% 不再是 LIKE 通配符。
            assertThat(sql).contains("strpos(lower(title),", "strpos(lower(COALESCE(description, '')),",
                            "strpos(lower(COALESCE(city, '')),", "WHERE lower(t) =")
                    .doesNotContain("LIKE");
            assertThat(filter.getParamNameValuePairs().values()).contains("java", "100%");
            return List.of();
        });

        service.searchPublished("Java", "100%", null, null, 10);
    }

    @Test
    void jobSalaryColumnsAreAlwaysWrittenSoNegotiableEditCanClearThem() {
        var info = TableInfoHelper.getTableInfo(HireUJobEntity.class);
        for (String column : List.of("salary_min", "salary_max")) {
            var field = info.getFieldList().stream()
                    .filter(item -> column.equals(item.getColumn())).findFirst().orElseThrow();
            // 默认 NOT_NULL 策略会把 null 从 SET 中剔除，导致固定薪资改成面议时违反 V19 约束。
            assertThat(field.getUpdateStrategy())
                    .isEqualTo(com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS);
        }
    }

    @Test
    void clampsNonPositiveSearchLimitToOne() {
        service.searchPublished(null, null, null, null, 0);

        verify(jobs).selectList(argThat(filter -> filter.getSqlSegment().endsWith("LIMIT 1")));
    }

    @Test
    void publicSearchKeepsTwoHundredJobLimit() {
        service.searchPublished(null, null);
        verify(jobs).selectList(argThat(filter -> filter.getSqlSegment().endsWith("LIMIT 200")));
    }

    @Test
    void hrCannotUpdateJobOwnedByAnotherAccount() {
        var hr = new AccountPrincipal(5L, AccountRole.HR, 0);
        when(jobs.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.update(hr, 99L, request()))
                .isInstanceOf(BusinessException.class)
                .hasMessage("岗位不存在");

        verify(jobs, never()).updateById(any(HireUJobEntity.class));
    }

    @Test
    void hrCanRemoveOwnedJobWithoutDeletingItsRow() {
        var hr = new AccountPrincipal(5L, AccountRole.HR, 0);
        when(jobs.update(isNull(), any())).thenReturn(1);

        service.delete(hr, 99L);

        verify(jobs).update(isNull(), argThat(update ->
                update.getSqlSet().contains("deleted_at=") && update.getSqlSet().contains("status=")));
        verify(jobs, never()).delete(any());
    }

    @Test
    void createStoresStructuredJobFieldsAndUniqueTags() {
        var hr = new AccountPrincipal(5L, AccountRole.HR, 0);
        var account = new com.scnu.interview_guide.modules.auth.entity.AccountEntity();
        account.setId(5L);
        account.setRole(AccountRole.HR);
        account.setEnabled(true);
        account.setNickname("用户hrhr");
        when(accounts.selectById(5L)).thenReturn(account);
        when(jobs.insert(any(HireUJobEntity.class))).thenAnswer(invocation -> {
            ((HireUJobEntity) invocation.getArgument(0)).setId(12L);
            return 1;
        });

        var result = service.create(hr, request());

        assertThat(result.employmentType()).isEqualTo(EmploymentType.FULL_TIME);
        assertThat(result.city()).isEqualTo("杭州");
        assertThat(result.salaryNegotiable()).isFalse();
        assertThat(result.salaryMin()).isEqualByComparingTo("15000");
        assertThat(result.salaryMax()).isEqualByComparingTo("25000");
        assertThat(result.experienceLevel()).isEqualTo(ExperienceLevel.ONE_TO_THREE_YEARS);
        assertThat(result.educationLevel()).isEqualTo(EducationLevel.BACHELOR);
        assertThat(result.skillTags()).containsExactly("Java", "Spring Boot", "PostgreSQL");
        assertThat(result.description()).isEqualTo("负责招聘平台后端服务设计、开发与维护。");
    }

    @Test
    void nonNegotiableSalaryRequiresOrderedMonthlyBounds() {
        var hr = new AccountPrincipal(5L, AccountRole.HR, 0);
        var invalid = new JobRequest("Java 工程师", EmploymentType.FULL_TIME, "杭州", false,
                new BigDecimal("25000"), new BigDecimal("15000"), ExperienceLevel.ONE_TO_THREE_YEARS,
                EducationLevel.BACHELOR, List.of("Java"), "岗位描述");

        assertThatThrownBy(() -> service.create(hr, invalid))
                .isInstanceOf(BusinessException.class)
                .hasMessage("月薪范围不正确");

        verify(jobs, never()).insert(any(HireUJobEntity.class));
    }

    @Test
    void negotiableSalaryMustNotIncludeBounds() {
        var hr = new AccountPrincipal(5L, AccountRole.HR, 0);
        var invalid = new JobRequest("Java 工程师", EmploymentType.FULL_TIME, "杭州", true,
                new BigDecimal("15000"), null, ExperienceLevel.ONE_TO_THREE_YEARS,
                EducationLevel.BACHELOR, List.of("Java"), "岗位描述");

        assertThatThrownBy(() -> service.create(hr, invalid))
                .isInstanceOf(BusinessException.class)
                .hasMessage("面议时不能填写薪资上下限");

        verify(jobs, never()).insert(any(HireUJobEntity.class));
    }

    private JobRequest request() {
        return new JobRequest("Java 后端开发工程师", EmploymentType.FULL_TIME, "杭州", false,
                new BigDecimal("15000"), new BigDecimal("25000"), ExperienceLevel.ONE_TO_THREE_YEARS,
                EducationLevel.BACHELOR, List.of(" Java ", "Spring Boot", "PostgreSQL", "java"),
                "负责招聘平台后端服务设计、开发与维护。");
    }
}
