package com.scnu.interview_guide.modules.hireuresume.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.entity.OnlineResumeEntity;
import com.scnu.interview_guide.modules.hireuresume.mapper.OnlineResumeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OnlineResumeService {
    private static final int MAX_RESULTS = 200;
    private final OnlineResumeMapper resumes;
    private final AccountMapper accounts;
    private final ObjectMapper json;

    /** 获取当前求职者的在线简历；首次进入时返回空表单。 */
    public OnlineResumeView getMine(AccountPrincipal candidate) {
        requireRole(candidate, AccountRole.CANDIDATE);
        OnlineResumeEntity resume = findByCandidate(candidate.id());
        return resume == null ? empty(candidate.id()) : toView(resume, requireCandidate(candidate.id()));
    }

    /** 保存在线简历；填写至少一项求职意向后默认公开。 */
    @Transactional
    public OnlineResumeView save(AccountPrincipal candidate, OnlineResumeRequest request) {
        requireRole(candidate, AccountRole.CANDIDATE);
        List<String> intentions = normalizeTags(request.jobIntentions(), 20);
        if (intentions.isEmpty()) throw bad("请至少填写一个求职意向");
        validatePeriods(request);

        OnlineResumeEntity resume = findByCandidate(candidate.id());
        boolean created = resume == null;
        if (created) {
            resume = new OnlineResumeEntity();
            resume.setCandidateAccountId(candidate.id());
            resume.setCreatedAt(LocalDateTime.now());
        }
        resume.setFullName(clean(request.fullName()));
        resume.setGender(request.gender());
        resume.setAge(request.age());
        resume.setJobIntentions(json.writeValueAsString(intentions));
        resume.setSkillTags(json.writeValueAsString(normalizeTags(request.skillTags(), 40)));
        resume.setWorkExperiences(json.writeValueAsString(safeList(request.workExperiences())));
        resume.setProjectExperiences(json.writeValueAsString(safeList(request.projectExperiences())));
        resume.setEducationExperiences(json.writeValueAsString(safeList(request.educationExperiences())));
        resume.setPublicResume(request.isPublic());
        resume.setUpdatedAt(LocalDateTime.now());
        if (created ? resumes.insert(resume) != 1 : resumes.updateById(resume) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存在线简历失败");
        }
        return toView(resume, requireCandidate(candidate.id()));
    }

    /** 搜索已公开且填写了求职意向的在线简历。 */
    public List<OnlineResumeView> searchForHr(AccountPrincipal hr, String query, String tag) {
        requireRole(hr, AccountRole.HR);
        String keyword = StringUtils.hasText(query) ? query.trim() : null;
        String selectedTag = StringUtils.hasText(tag) ? tag.trim() : null;
        LambdaQueryWrapper<OnlineResumeEntity> filter = Wrappers.<OnlineResumeEntity>lambdaQuery()
                .eq(OnlineResumeEntity::isPublicResume, true)
                .apply("job_intentions <> '[]'::jsonb")
                .apply(keyword != null, "(full_name ILIKE {0} OR job_intentions::text ILIKE {0} "
                        + "OR skill_tags::text ILIKE {0} OR work_experiences::text ILIKE {0} "
                        + "OR project_experiences::text ILIKE {0})", "%" + keyword + "%")
                .apply(selectedTag != null, "(job_intentions @> jsonb_build_array({0}) "
                        + "OR skill_tags @> jsonb_build_array({0}))", selectedTag)
                .orderByDesc(OnlineResumeEntity::getUpdatedAt)
                .last("LIMIT " + MAX_RESULTS);
        return resumes.selectList(filter).stream()
                .filter(resume -> activeCandidate(resume.getCandidateAccountId()) != null)
                .map(resume -> toView(resume, requireCandidate(resume.getCandidateAccountId())))
                .toList();
    }

    /** 获取 HR 可见的求职者在线简历，不返回联系方式。 */
    public OnlineResumeView getPublicForHr(AccountPrincipal hr, Long candidateId) {
        requireRole(hr, AccountRole.HR);
        OnlineResumeEntity resume = findByCandidate(candidateId);
        if (resume == null || !resume.isPublicResume() || activeCandidate(candidateId) == null
                || readTags(resume.getJobIntentions()).isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "在线简历不存在或未公开");
        }
        return toView(resume, requireCandidate(candidateId));
    }

    /** 在聊天页面展示仍公开的在线简历；联系方式始终由沟通服务单独授权。 */
    public OnlineResumeView getVisibleForConversation(AccountPrincipal hr, Long candidateId) {
        requireRole(hr, AccountRole.HR);
        OnlineResumeEntity resume = findByCandidate(candidateId);
        if (resume == null || !resume.isPublicResume() || activeCandidate(candidateId) == null
                || readTags(resume.getJobIntentions()).isEmpty()) return null;
        return toView(resume, requireCandidate(candidateId));
    }

    /** 生成已由求职者发送或确认分享的在线简历 PDF。 */
    public OnlineResumeView getForSharing(Long candidateId) {
        OnlineResumeEntity resume = findByCandidate(candidateId);
        if (resume == null) throw new BusinessException(ErrorCode.NOT_FOUND, "在线简历不存在");
        return toView(resume, requireCandidate(candidateId));
    }

    private OnlineResumeEntity findByCandidate(Long id) {
        return resumes.selectOne(Wrappers.<OnlineResumeEntity>lambdaQuery()
                .eq(OnlineResumeEntity::getCandidateAccountId, id));
    }

    private AccountEntity activeCandidate(Long id) {
        AccountEntity account = accounts.selectById(id);
        return account != null && account.isEnabled() && account.getRole() == AccountRole.CANDIDATE ? account : null;
    }

    private AccountEntity requireCandidate(Long id) {
        AccountEntity account = activeCandidate(id);
        if (account == null) throw new BusinessException(ErrorCode.NOT_FOUND, "求职者账号不存在");
        return account;
    }

    private OnlineResumeView toView(OnlineResumeEntity resume, AccountEntity account) {
        return new OnlineResumeView(resume.getId(), account.getId(), account.getNickname(), null,
                resume.getFullName(), resume.getGender(), resume.getAge(),
                readTags(resume.getJobIntentions()), readTags(resume.getSkillTags()),
                read(resume.getWorkExperiences(), new TypeReference<>() {}),
                read(resume.getProjectExperiences(), new TypeReference<>() {}),
                read(resume.getEducationExperiences(), new TypeReference<>() {}), resume.isPublicResume(), resume.getUpdatedAt());
    }

    private OnlineResumeView empty(Long candidateId) {
        AccountEntity account = requireCandidate(candidateId);
        return new OnlineResumeView(null, candidateId, account.getNickname(), null, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of(), true, null);
    }

    private List<String> readTags(String value) {
        return read(value, new TypeReference<>() {});
    }

    private <T> T read(String value, TypeReference<T> type) {
        try {
            return json.readValue(value == null ? "[]" : value, type);
        } catch (RuntimeException error) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取在线简历失败");
        }
    }

    private List<String> normalizeTags(List<String> values, int limit) {
        if (values == null) return List.of();
        return values.stream().map(this::clean).filter(StringUtils::hasText).distinct().limit(limit).toList();
    }

    private String clean(String value) {
        return value == null ? null : value.trim();
    }

    private <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private void validatePeriods(OnlineResumeRequest request) {
        if (request.workExperiences() != null && request.workExperiences().stream()
                .anyMatch(item -> item == null || invalidPeriod(item.startDate(), item.endDate()) || (item.current() && item.endDate() != null))) {
            throw bad("工作经历时间范围不正确");
        }
        if (request.projectExperiences() != null && request.projectExperiences().stream()
                .anyMatch(item -> item == null || invalidPeriod(item.startDate(), item.endDate()))) {
            throw bad("项目经历时间范围不正确");
        }
        if (request.educationExperiences() != null && request.educationExperiences().stream()
                .anyMatch(item -> item == null || invalidPeriod(item.startDate(), item.endDate()))) {
            throw bad("教育经历时间范围不正确");
        }
    }

    private boolean invalidPeriod(java.time.LocalDate start, java.time.LocalDate end) {
        return start != null && end != null && end.isBefore(start);
    }

    private void requireRole(AccountPrincipal account, AccountRole role) {
        if (account == null || account.role() != role) throw new BusinessException(ErrorCode.FORBIDDEN, "当前身份不能访问该简历");
    }

    private static BusinessException bad(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST, message);
    }
}
