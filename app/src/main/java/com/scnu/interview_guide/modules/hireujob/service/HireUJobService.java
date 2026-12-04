package com.scnu.interview_guide.modules.hireujob.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireujob.dto.JobRequest;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.entity.HireUJobEntity;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.mapper.HireUJobMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HireUJobService {
    private static final int MAX_LIST_SIZE = 200;

    private final HireUJobMapper jobs;
    private final AccountMapper accounts;
    private final ObjectMapper json;

    /** 按岗位名称、描述或技术标签搜索，并可按单个技术标签筛选。 */
    public List<JobView> searchPublished(String query, String skillTag) {
        return searchPublished(query, skillTag, null, null, MAX_LIST_SIZE);
    }

    /** 在截取结果前筛选城市、用工类型及活跃 HR 的已发布岗位。 */
    public List<JobView> searchPublished(String query, String skillTag, String city,
                                         EmploymentType employmentType, int limit) {
        return searchPublished(query, skillTag, city, employmentType, limit, null, false);
    }

    /** 在 SQL 截取前额外排除指定求职者已沟通过的岗位。 */
    public List<JobView> searchPublished(String query, String skillTag, String city,
                                         EmploymentType employmentType, int limit,
                                         Long candidateAccountId, boolean excludeCommunicated) {
        String text = StringUtils.hasText(query) ? query.trim() : null;
        String selectedTag = StringUtils.hasText(skillTag) ? skillTag.trim() : null;
        String selectedCity = StringUtils.hasText(city) ? city.trim() : null;
        // 统一转小写并用 strpos 匹配，小写关键词能命中 “Java”，用户输入的 % 和 _ 也不会变成通配符。
        String textPattern = text == null ? null : text.toLowerCase(Locale.ROOT);
        String cityPattern = selectedCity == null ? null : selectedCity.toLowerCase(Locale.ROOT);
        String tagPattern = selectedTag == null ? null : selectedTag.toLowerCase(Locale.ROOT);
        LambdaQueryWrapper<HireUJobEntity> filter = Wrappers.<HireUJobEntity>lambdaQuery()
                .eq(HireUJobEntity::getStatus, JobStatus.PUBLISHED)
                .isNull(HireUJobEntity::getDeletedAt)
                .inSql(HireUJobEntity::getHrAccountId, "SELECT id FROM hireu_accounts WHERE enabled = TRUE AND role = 'HR'")
                .apply(cityPattern != null, "strpos(lower(city), {0}) > 0", cityPattern)
                .eq(employmentType != null, HireUJobEntity::getEmploymentType, employmentType)
                .apply(tagPattern != null, "EXISTS (SELECT 1 FROM jsonb_array_elements_text(skill_tags) t "
                        + "WHERE lower(t) = {0})", tagPattern)
                .apply(excludeCommunicated && candidateAccountId != null,
                        "NOT EXISTS (SELECT 1 FROM hireu_conversations c WHERE c.job_id = hireu_jobs.id "
                                + "AND c.candidate_account_id = {0})", candidateAccountId)
                .and(textPattern != null, nested -> nested
                        .apply("strpos(lower(title), {0}) > 0", textPattern)
                        .or().apply("strpos(lower(COALESCE(description, '')), {0}) > 0", textPattern)
                        .or().apply("strpos(lower(COALESCE(city, '')), {0}) > 0", textPattern)
                        .or().apply("EXISTS (SELECT 1 FROM jsonb_array_elements_text(skill_tags) t "
                                + "WHERE strpos(lower(t), {0}) > 0)", textPattern))
                .orderByDesc(HireUJobEntity::getCreatedAt, HireUJobEntity::getId)
                .last("LIMIT " + Math.clamp(limit, 1, MAX_LIST_SIZE));
        return toViews(jobs.selectList(filter));
    }

    /** 返回指定 HR 自己已发布且未撤下的岗位，供 HR 助手选择沟通岗位。 */
    public List<JobView> listPublishedForHr(Long hrAccountId) {
        return toViews(jobs.selectList(Wrappers.<HireUJobEntity>lambdaQuery()
                .eq(HireUJobEntity::getHrAccountId, hrAccountId)
                .eq(HireUJobEntity::getStatus, JobStatus.PUBLISHED)
                .isNull(HireUJobEntity::getDeletedAt)
                .orderByDesc(HireUJobEntity::getCreatedAt, HireUJobEntity::getId)));
    }

    /** 返回招聘广场中已发布岗位使用的技术标签。 */
    public List<String> listPublishedSkillTags() {
        return jobs.findPublishedSkillTags();
    }

    /** 获取求职者可见的岗位详情。 */
    public JobView getPublished(Long id) {
        HireUJobEntity job = jobs.selectById(id);
        if (job == null || job.getDeletedAt() != null || job.getStatus() != JobStatus.PUBLISHED) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在或已关闭");
        }
        AccountEntity hr = activeHr(job.getHrAccountId());
        if (hr == null) throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在或已关闭");
        return toView(job, hr);
    }

    /** 获取 HR 自己已发布岗位的摘要；岗位属于他人或已关闭时拒绝。 */
    public JobView requireOwnPublished(Long hrAccountId, Long jobId) {
        HireUJobEntity job = jobs.selectById(jobId);
        if (job == null) throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在");
        if (!Objects.equals(job.getHrAccountId(), hrAccountId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "请选择自己发布的岗位");
        }
        if (job.getDeletedAt() != null || job.getStatus() != JobStatus.PUBLISHED) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在或已关闭");
        }
        return toView(job, requireHrAccount(hrAccountId));
    }

    /** 获取当前 HR 发布的岗位。 */
    public List<JobView> listMine(AccountPrincipal hr) {
        List<HireUJobEntity> mine = jobs.selectList(Wrappers.<HireUJobEntity>lambdaQuery()
                .eq(HireUJobEntity::getHrAccountId, hr.id())
                .isNull(HireUJobEntity::getDeletedAt)
                .orderByDesc(HireUJobEntity::getCreatedAt));
        return toViews(mine);
    }

    /** 创建并立即发布岗位，岗位归当前 HR 账号所有。 */
    @Transactional
    public JobView create(AccountPrincipal hr, JobRequest request) {
        validateSalary(request);
        HireUJobEntity job = new HireUJobEntity();
        copy(request, job);
        job.setHrAccountId(hr.id());
        job.setStatus(JobStatus.PUBLISHED);
        LocalDateTime now = LocalDateTime.now();
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        if (jobs.insert(job) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "发布岗位失败");
        }
        return toView(job, requireHrAccount(hr.id()));
    }

    /** 修改当前 HR 自己发布的岗位。 */
    @Transactional
    public JobView update(AccountPrincipal hr, Long id, JobRequest request) {
        validateSalary(request);
        HireUJobEntity job = findOwnedJob(hr.id(), id);
        copy(request, job);
        job.setUpdatedAt(LocalDateTime.now());
        if (jobs.updateById(job) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新岗位失败");
        }
        return toView(job, requireHrAccount(hr.id()));
    }

    /** 开放或关闭当前 HR 自己发布的岗位。 */
    @Transactional
    public JobView setStatus(AccountPrincipal hr, Long id, JobStatus status) {
        HireUJobEntity job = findOwnedJob(hr.id(), id);
        job.setStatus(status);
        job.setUpdatedAt(LocalDateTime.now());
        if (jobs.updateById(job) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新岗位状态失败");
        }
        return toView(job, requireHrAccount(hr.id()));
    }

    /** 撤下当前 HR 的岗位，保留已有会话所需的岗位记录。 */
    @Transactional
    public void delete(AccountPrincipal hr, Long id) {
        LocalDateTime now = LocalDateTime.now();
        if (jobs.update(null, Wrappers.<HireUJobEntity>lambdaUpdate()
                .eq(HireUJobEntity::getId, id)
                .eq(HireUJobEntity::getHrAccountId, hr.id())
                .isNull(HireUJobEntity::getDeletedAt)
                .set(HireUJobEntity::getStatus, JobStatus.CLOSED)
                .set(HireUJobEntity::getDeletedAt, now)
                .set(HireUJobEntity::getUpdatedAt, now)) != 1) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在");
        }
    }

    private HireUJobEntity findOwnedJob(Long hrId, Long jobId) {
        HireUJobEntity job = jobs.selectOne(ownedJobFilter(hrId, jobId).last("FOR UPDATE"));
        if (job == null) throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在");
        return job;
    }

    private LambdaQueryWrapper<HireUJobEntity> ownedJobFilter(Long hrId, Long jobId) {
        return Wrappers.<HireUJobEntity>lambdaQuery()
                .eq(HireUJobEntity::getId, jobId)
                .eq(HireUJobEntity::getHrAccountId, hrId)
                .isNull(HireUJobEntity::getDeletedAt);
    }

    private AccountEntity activeHr(Long id) {
        AccountEntity account = accounts.selectById(id);
        return account != null && account.isEnabled() && account.getRole() == AccountRole.HR ? account : null;
    }

    private AccountEntity requireHrAccount(Long id) {
        AccountEntity account = activeHr(id);
        if (account == null) throw new BusinessException(ErrorCode.UNAUTHORIZED, "HR 账号不可用");
        return account;
    }

    private List<JobView> toViews(List<HireUJobEntity> rows) {
        if (rows.isEmpty()) return List.of();
        List<Long> hrIds = rows.stream().map(HireUJobEntity::getHrAccountId).distinct().toList();
        Map<Long, AccountEntity> owners = accounts.selectByIds(hrIds).stream()
                .filter(AccountEntity::isEnabled)
                .filter(account -> account.getRole() == AccountRole.HR)
                .collect(Collectors.toMap(AccountEntity::getId, Function.identity()));
        return rows.stream().map(job -> {
            AccountEntity hr = owners.get(job.getHrAccountId());
            return hr == null ? null : toView(job, hr);
        }).filter(Objects::nonNull).toList();
    }

    private JobView toView(HireUJobEntity job, AccountEntity hr) {
        return new JobView(job.getId(), job.getTitle(), job.getEmploymentType(), job.getCity(),
                job.isSalaryNegotiable(), job.getSalaryMin(), job.getSalaryMax(), job.getExperienceLevel(),
                job.getEducationLevel(), json.readValue(job.getSkillTagsJson(), new TypeReference<>() {}),
                job.getDescription(), hr.getNickname(), job.getStatus(), job.getCreatedAt(), job.getUpdatedAt());
    }

    private void copy(JobRequest request, HireUJobEntity job) {
        job.setTitle(request.title().trim());
        job.setEmploymentType(request.employmentType());
        job.setCity(request.city().trim());
        job.setSalaryNegotiable(request.salaryNegotiable());
        job.setSalaryMin(request.salaryNegotiable() ? null : request.salaryMin());
        job.setSalaryMax(request.salaryNegotiable() ? null : request.salaryMax());
        job.setExperienceLevel(request.experienceLevel());
        job.setEducationLevel(request.educationLevel());
        job.setSkillTagsJson(json.writeValueAsString(normalizeTags(request.skillTags())));
        job.setDescription(request.description().trim());
    }

    private void validateSalary(JobRequest request) {
        if (request.salaryNegotiable() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择薪资方式");
        }
        if (request.salaryNegotiable()) {
            if (request.salaryMin() != null || request.salaryMax() != null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "面议时不能填写薪资上下限");
            }
            return;
        }
        if (request.salaryMin() == null || request.salaryMax() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写月薪上下限或选择面议");
        }
        if (request.salaryMin().signum() <= 0 || request.salaryMax().signum() <= 0
                || request.salaryMin().compareTo(request.salaryMax()) > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "月薪范围不正确");
        }
    }

    private List<String> normalizeTags(List<String> values) {
        Map<String, String> unique = new LinkedHashMap<>();
        for (String value : values == null ? List.<String>of() : values) {
            if (!StringUtils.hasText(value)) continue;
            String tag = value.trim();
            unique.putIfAbsent(tag.toLowerCase(Locale.ROOT), tag);
        }
        return new ArrayList<>(unique.values());
    }
}
