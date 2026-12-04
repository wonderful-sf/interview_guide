package com.scnu.interview_guide.modules.assistant.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.assistant.dto.AssistantCandidateSummary;
import com.scnu.interview_guide.modules.assistant.dto.AssistantJobSummary;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService.ConversationBrief;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.entity.OnlineResumeEntity;
import com.scnu.interview_guide.modules.hireuresume.mapper.OnlineResumeMapper;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HrAssistantToolService {
    private static final int MAX_CANDIDATES = 20;

    private final AccountMapper accounts;
    private final HireUJobService jobs;
    private final OnlineResumeMapper resumes;
    private final OnlineResumeService onlineResumes;
    private final HireUConversationService conversations;

    /** 返回该 HR 自己已发布岗位摘要，供助手确认沟通岗位。 */
    public List<AssistantJobSummary> context(Long hrAccountId) {
        requireActiveHr(hrAccountId);
        return jobs.listPublishedForHr(hrAccountId).stream().map(AssistantJobSummary::from).toList();
    }

    /** 在 SQL 截断前完成公开性、账号状态与已沟通过滤，并按命中标签数粗排。 */
    public List<AssistantCandidateSummary> searchCandidates(Long hrAccountId, String query,
                                                            List<String> skillTags, Long jobId,
                                                            boolean excludeCommunicated, int limit) {
        requireActiveHr(hrAccountId);
        List<String> tags = cleanTags(skillTags);
        boolean explicitTags = !tags.isEmpty();
        if (jobId != null) {
            JobView job = jobs.requireOwnPublished(hrAccountId, jobId);
            // 未显式给标签时用岗位自身标签做软排序，不作为硬筛选条件。
            if (!explicitTags) tags = cleanTags(job.skillTags());
        }
        String keyword = StringUtils.hasText(query) ? "%" + query.trim() + "%" : null;
        List<OnlineResumeEntity> rows = resumes.searchPublicForHrAssistant(hrAccountId, jobId, keyword,
                tags, explicitTags, excludeCommunicated, Math.clamp(limit, 1, MAX_CANDIDATES));
        if (rows.isEmpty()) return List.of();

        List<Long> candidateIds = rows.stream().map(OnlineResumeEntity::getCandidateAccountId).toList();
        Map<Long, AccountEntity> owners = accounts.selectByIds(candidateIds).stream()
                .collect(Collectors.toMap(AccountEntity::getId, Function.identity()));
        Map<Long, Map<Long, ConversationBrief>> existing =
                conversations.findByHrAndCandidates(hrAccountId, candidateIds);
        return rows.stream()
                .map(row -> summarize(onlineResumes.toView(row, owners.get(row.getCandidateAccountId())),
                        existing.getOrDefault(row.getCandidateAccountId(), Map.of()), jobId))
                .toList();
    }

    private static List<String> cleanTags(List<String> tags) {
        return tags == null ? List.of()
                : tags.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
    }

    /** 重检活跃 HR、活跃求职者与简历公开状态后返回候选人摘要。 */
    public AssistantCandidateSummary candidate(Long hrAccountId, Long candidateId, Long jobId) {
        requireActiveHr(hrAccountId);
        if (jobId != null) jobs.requireOwnPublished(hrAccountId, jobId);
        OnlineResumeView resume = onlineResumes.getPublicForHr(candidateId);
        Map<Long, ConversationBrief> existing = conversations
                .findByHrAndCandidates(hrAccountId, List.of(candidateId)).getOrDefault(candidateId, Map.of());
        return summarize(resume, existing, jobId);
    }

    private AssistantCandidateSummary summarize(OnlineResumeView resume,
                                                Map<Long, ConversationBrief> existing, Long jobId) {
        ConversationBrief current = jobId == null ? null : existing.get(jobId);
        return new AssistantCandidateSummary(resume.candidateAccountId(),
                StringUtils.hasText(resume.fullName()) ? resume.fullName() : resume.nickname(),
                resume.gender(), resume.age(), resume.jobIntentions(), resume.skillTags(),
                resume.workExperiences(), resume.projectExperiences(), resume.educationExperiences(),
                !existing.isEmpty(), existing.keySet().stream().sorted().toList(),
                current == null ? null : current.conversationId(),
                current == null ? null : current.status());
    }

    private AccountEntity requireActiveHr(Long hrAccountId) {
        AccountEntity account = accounts.selectById(hrAccountId);
        if (account == null || !account.isEnabled() || account.getRole() != AccountRole.HR) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "HR 账号不存在");
        }
        return account;
    }
}
