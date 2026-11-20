package com.scnu.interview_guide.modules.hireucommunication.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConsentRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.ContactView;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationListItem;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationMessageView;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationView;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUConversationEntity;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUMessageEntity;
import com.scnu.interview_guide.modules.hireucommunication.enums.HireUMessageType;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUConversationMapper;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUMessageMapper;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.entity.HireUJobEntity;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.mapper.HireUJobMapper;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HireUConversationService {
    private static final int MAX_CONVERSATIONS = 200;
    private final HireUConversationMapper conversations;
    private final HireUMessageMapper messages;
    private final HireUJobMapper jobs;
    private final AccountMapper accounts;
    private final OnlineResumeService resumes;
    private final PdfExportService pdf;
    private final ObjectMapper json;

    /** 求职者从已发布岗位发起沟通，并将个人招呼语作为第一条消息。 */
    @Transactional
    public Long startForCandidate(AccountPrincipal candidate, Long jobId) {
        requireRole(candidate, AccountRole.CANDIDATE);
        HireUJobEntity job = requirePublishedJob(jobId);
        AccountEntity hr = requireActiveHr(job.getHrAccountId());
        HireUConversationEntity existing = findByCandidateJob(candidate.id(), jobId);
        if (existing != null) return existing.getId();

        LocalDateTime now = LocalDateTime.now();
        int inserted = conversations.insertIfAbsent(candidate.id(), hr.getId(), jobId, now);
        HireUConversationEntity conversation = findByCandidateJob(candidate.id(), jobId);
        if (conversation == null) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "创建沟通失败");
        if (inserted == 1) addMessage(conversation, candidate.id(), HireUMessageType.GREETING,
                greeting(accounts.selectById(candidate.id()), "你好，我对这个岗位感兴趣，希望进一步沟通。"));
        return conversation.getId();
    }

    /** HR 从公开简历发起沟通，必须选择自己已发布的岗位。 */
    @Transactional
    public Long startForHr(AccountPrincipal hr, Long candidateId, Long jobId) {
        requireRole(hr, AccountRole.HR);
        requireActiveCandidate(candidateId);
        resumes.getPublicForHr(hr, candidateId);
        HireUJobEntity job = requirePublishedJob(jobId);
        if (!Objects.equals(job.getHrAccountId(), hr.id())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "请选择自己发布的岗位");
        }
        HireUConversationEntity existing = findByCandidateJob(candidateId, jobId);
        if (existing != null) return existing.getId();

        LocalDateTime now = LocalDateTime.now();
        int inserted = conversations.insertIfAbsent(candidateId, hr.id(), jobId, now);
        HireUConversationEntity conversation = findByCandidateJob(candidateId, jobId);
        if (conversation == null) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "创建沟通失败");
        if (inserted == 1) addMessage(conversation, hr.id(), HireUMessageType.GREETING,
                greeting(accounts.selectById(hr.id()), "你好，我看了你的在线简历，想和你聊聊这个岗位。"));
        return conversation.getId();
    }

    /** 返回当前 HR 或求职者最近的会话，包含已结束会话。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ConversationListItem> list(AccountPrincipal principal) {
        requireCommunicationRole(principal);
        LambdaQueryWrapper<HireUConversationEntity> filter = Wrappers.lambdaQuery();
        if (principal.role() == AccountRole.HR) filter.eq(HireUConversationEntity::getHrAccountId, principal.id());
        else filter.eq(HireUConversationEntity::getCandidateAccountId, principal.id());
        List<HireUConversationEntity> recent = conversations.selectList(
                filter.orderByDesc(HireUConversationEntity::getUpdatedAt, HireUConversationEntity::getId)
                        .last("LIMIT " + MAX_CONVERSATIONS));
        if (recent.isEmpty()) return List.of();

        List<Long> peerIds = recent.stream().map(item -> counterpartId(principal, item)).distinct().toList();
        Map<Long, AccountEntity> peers = accounts.selectList(Wrappers.<AccountEntity>lambdaQuery()
                        .select(AccountEntity::getId, AccountEntity::getNickname, AccountEntity::getAvatarKey)
                        .in(AccountEntity::getId, peerIds)).stream()
                .collect(Collectors.toMap(AccountEntity::getId, Function.identity()));
        List<Long> jobIds = recent.stream().map(HireUConversationEntity::getJobId).distinct().toList();
        Map<Long, HireUJobEntity> jobTitles = jobs.selectList(Wrappers.<HireUJobEntity>lambdaQuery()
                        .select(HireUJobEntity::getId, HireUJobEntity::getTitle)
                        .in(HireUJobEntity::getId, jobIds)).stream()
                .collect(Collectors.toMap(HireUJobEntity::getId, Function.identity()));
        Map<Long, HireUMessageEntity> latest = latestByConversation(
                recent.stream().map(HireUConversationEntity::getId).toList(), false);
        Map<Long, HireUMessageEntity> latestSpoken = latestByConversation(
                recent.stream().filter(item -> "ACTIVE".equals(item.getStatus()))
                        .map(HireUConversationEntity::getId).toList(), true);

        return recent.stream().map(item -> toListItem(principal, item,
                peers.get(counterpartId(principal, item)), jobTitles.get(item.getJobId()),
                latest.get(item.getId()), latestSpoken.get(item.getId()))).toList();
    }

    /** 获取会话详情；传入游标时只返回其后的消息。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ConversationView get(AccountPrincipal principal, Long conversationId, Long afterMessageId) {
        if (afterMessageId != null && afterMessageId < 0) throw bad("消息游标不能小于 0");
        HireUConversationEntity conversation = requireConversation(principal, conversationId, false);
        return toView(principal, conversation, afterMessageId);
    }

    /** 返回当前会话对方的账号 ID，供头像下载接口在参与者权限校验后使用。 */
    public Long counterpartAvatarAccountId(AccountPrincipal principal, Long conversationId) {
        HireUConversationEntity conversation = requireConversation(principal, conversationId, false);
        return counterpartId(principal, conversation);
    }

    /** 发送文本消息；双方按轮流发送的方式交流。 */
    @Transactional
    public ConversationView sendMessage(AccountPrincipal principal, Long conversationId, String content) {
        HireUConversationEntity conversation = requireConversation(principal, conversationId, true);
        requireActive(conversation);
        HireUMessageEntity previous = latestTextMessage(conversationId);
        if (!canSendText(principal, conversation, previous)) {
            throw bad("请等待对方回复后再发送下一条消息");
        }
        String normalized = content == null ? "" : content.trim();
        if (!StringUtils.hasText(normalized) || normalized.length() > 4000) {
            throw bad("消息不能为空且不能超过 4000 个字符");
        }
        if (previous != null) unlockActions(conversation);
        addMessage(conversation, principal.id(), HireUMessageType.TEXT, normalized);
        return toView(principal, conversation);
    }

    /** 发起联系方式交换申请；对方同意后双方的手机号和微信号才会互相展示。 */
    @Transactional
    public ConversationView requestContacts(AccountPrincipal principal, Long id) {
        HireUConversationEntity conversation = requireConversation(principal, id, true);
        requireActionAvailable(principal, conversation, conversation.getContactStatus());
        AccountEntity self = requireActiveAccount(principal.id());
        AccountEntity peer = requireActiveAccount(counterpartId(principal, conversation));
        if (!hasContact(self) || !hasContact(peer)) throw bad("双方都需要先填写手机号或微信号");
        conversation.setContactStatus("PENDING");
        conversation.setContactRequestedBy(principal.id());
        update(conversation);
        addMessage(conversation, principal.id(), HireUMessageType.CONTACT_REQUEST, "申请交换联系方式");
        return toView(principal, conversation);
    }

    /** 记录联系方式申请的接受或拒绝。 */
    @Transactional
    public ConversationView respondContacts(AccountPrincipal principal, Long id, ConsentRequest request) {
        HireUConversationEntity conversation = requireConversation(principal, id, true);
        requirePendingResponse(principal, conversation, conversation.getContactStatus(), conversation.getContactRequestedBy());
        conversation.setContactStatus(request.accepted() ? "SHARED" : "AVAILABLE");
        conversation.setContactRequestedBy(null);
        update(conversation);
        addMessage(conversation, principal.id(), request.accepted()
                ? HireUMessageType.CONTACT_ACCEPTED : HireUMessageType.CONTACT_DECLINED,
                request.accepted() ? "已同意交换联系方式" : "暂不同意交换联系方式");
        return toView(principal, conversation);
    }

    /** HR 在完成双向沟通后申请求职者的在线简历 PDF。 */
    @Transactional
    public ConversationView requestResume(AccountPrincipal hr, Long id) {
        requireRole(hr, AccountRole.HR);
        HireUConversationEntity conversation = requireConversation(hr, id, true);
        requireActionAvailable(hr, conversation, conversation.getResumeStatus());
        resumes.getForSharing(conversation.getCandidateAccountId());
        conversation.setResumeStatus("PENDING");
        conversation.setResumeRequestedBy(hr.id());
        update(conversation);
        addMessage(conversation, hr.id(), HireUMessageType.RESUME_REQUEST, "申请接收在线简历 PDF");
        return toView(hr, conversation);
    }

    /** 求职者接受或拒绝 HR 的在线简历申请。 */
    @Transactional
    public ConversationView respondResume(AccountPrincipal candidate, Long id, ConsentRequest request) {
        requireRole(candidate, AccountRole.CANDIDATE);
        HireUConversationEntity conversation = requireConversation(candidate, id, true);
        requirePendingResponse(candidate, conversation, conversation.getResumeStatus(), conversation.getResumeRequestedBy());
        if (request.accepted()) saveResumeSnapshot(conversation, resumes.getForSharing(candidate.id()));
        conversation.setResumeStatus(request.accepted() ? "SHARED" : "AVAILABLE");
        conversation.setResumeRequestedBy(null);
        update(conversation);
        addMessage(conversation, candidate.id(), request.accepted()
                ? HireUMessageType.RESUME_ACCEPTED : HireUMessageType.RESUME_DECLINED,
                request.accepted() ? "已同意分享在线简历" : "暂不同意分享在线简历");
        return toView(candidate, conversation);
    }

    /** 求职者主动向 HR 分享在线简历 PDF。 */
    @Transactional
    public ConversationView shareResume(AccountPrincipal candidate, Long id) {
        requireRole(candidate, AccountRole.CANDIDATE);
        HireUConversationEntity conversation = requireConversation(candidate, id, true);
        requireActionAvailable(candidate, conversation, conversation.getResumeStatus());
        saveResumeSnapshot(conversation, resumes.getForSharing(candidate.id()));
        conversation.setResumeStatus("SHARED");
        conversation.setResumeRequestedBy(null);
        update(conversation);
        addMessage(conversation, candidate.id(), HireUMessageType.RESUME_SHARED, "已分享在线简历 PDF");
        return toView(candidate, conversation);
    }

    /** 下载已由求职者主动分享或确认分享的在线简历 PDF。 */
    public byte[] downloadSharedResume(AccountPrincipal hr, Long id) {
        requireRole(hr, AccountRole.HR);
        HireUConversationEntity conversation = requireConversation(hr, id, false);
        if (!"SHARED".equals(conversation.getResumeStatus()) || !actionsUnlocked(conversation)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "求职者尚未分享在线简历");
        }
        if (conversation.getResumeSnapshotJson() == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "共享的在线简历快照不存在");
        }
        OnlineResumeView snapshot = json.readValue(conversation.getResumeSnapshotJson(), OnlineResumeView.class);
        return pdf.exportOnlineResume(snapshot);
    }

    /** 将不感兴趣状态交由对方确认。 */
    @Transactional
    public ConversationView markNotInterested(AccountPrincipal principal, Long id) {
        HireUConversationEntity conversation = requireConversation(principal, id, true);
        requireActive(conversation);
        conversation.setStatus("DECLINED_PENDING");
        conversation.setDeclinedBy(principal.id());
        update(conversation);
        addMessage(conversation, principal.id(), HireUMessageType.NOT_INTERESTED, "对方暂时不感兴趣，等待确认");
        return toView(principal, conversation);
    }

    /** 对方确认不感兴趣后软关闭会话，并保留在双方消息列表。 */
    @Transactional
    public ConversationView confirmClose(AccountPrincipal principal, Long id) {
        HireUConversationEntity conversation = requireConversation(principal, id, true);
        if (!"DECLINED_PENDING".equals(conversation.getStatus())
                || Objects.equals(conversation.getDeclinedBy(), principal.id())) {
            throw bad("当前会话没有等待你确认的不感兴趣请求");
        }
        conversation.setStatus("CLOSED");
        update(conversation);
        addMessage(conversation, principal.id(), HireUMessageType.NOT_INTERESTED_CONFIRMED, "已确认结束沟通");
        return toView(principal, conversation);
    }

    private HireUConversationEntity requireConversation(AccountPrincipal principal, Long id, boolean lock) {
        requireCommunicationRole(principal);
        LambdaQueryWrapper<HireUConversationEntity> filter = Wrappers.<HireUConversationEntity>lambdaQuery()
                .eq(HireUConversationEntity::getId, id)
                .and(query -> query.eq(HireUConversationEntity::getCandidateAccountId, principal.id())
                        .or().eq(HireUConversationEntity::getHrAccountId, principal.id()));
        if (lock) filter.last("FOR UPDATE");
        HireUConversationEntity conversation = conversations.selectOne(filter);
        if (conversation == null) throw new BusinessException(ErrorCode.NOT_FOUND, "沟通不存在");
        return conversation;
    }

    private HireUConversationEntity findByCandidateJob(Long candidateId, Long jobId) {
        return conversations.selectOne(Wrappers.<HireUConversationEntity>lambdaQuery()
                .eq(HireUConversationEntity::getCandidateAccountId, candidateId)
                .eq(HireUConversationEntity::getJobId, jobId));
    }

    private HireUJobEntity requirePublishedJob(Long id) {
        HireUJobEntity job = jobs.selectOne(Wrappers.<HireUJobEntity>lambdaQuery()
                .eq(HireUJobEntity::getId, id)
                .eq(HireUJobEntity::getStatus, JobStatus.PUBLISHED)
                .isNull(HireUJobEntity::getDeletedAt)
                .last("FOR SHARE"));
        if (job == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在或已关闭");
        }
        return job;
    }

    private AccountEntity requireActiveHr(Long id) {
        AccountEntity account = requireActiveAccount(id);
        if (account.getRole() != AccountRole.HR) throw new BusinessException(ErrorCode.NOT_FOUND, "HR 账号不存在");
        return account;
    }

    private AccountEntity requireActiveCandidate(Long id) {
        AccountEntity account = requireActiveAccount(id);
        if (account.getRole() != AccountRole.CANDIDATE) throw new BusinessException(ErrorCode.NOT_FOUND, "求职者账号不存在");
        return account;
    }

    private AccountEntity requireActiveAccount(Long id) {
        AccountEntity account = accounts.selectById(id);
        if (account == null || !account.isEnabled()) throw new BusinessException(ErrorCode.NOT_FOUND, "账号不可用");
        return account;
    }

    private void requireCommunicationRole(AccountPrincipal principal) {
        if (principal == null || (principal.role() != AccountRole.CANDIDATE && principal.role() != AccountRole.HR)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前身份不能访问沟通");
        }
    }

    private void requireRole(AccountPrincipal principal, AccountRole role) {
        if (principal == null || principal.role() != role) throw new BusinessException(ErrorCode.FORBIDDEN, "当前身份不能执行此操作");
    }

    private void requireActive(HireUConversationEntity conversation) {
        if (!"ACTIVE".equals(conversation.getStatus())) throw bad("该会话当前不可发送消息");
        requireActiveAccount(conversation.getCandidateAccountId());
        requireActiveAccount(conversation.getHrAccountId());
    }

    private boolean canSendText(AccountPrincipal principal, HireUConversationEntity conversation,
                                HireUMessageEntity latestSpoken) {
        return "ACTIVE".equals(conversation.getStatus())
                && (latestSpoken == null || !Objects.equals(latestSpoken.getSenderAccountId(), principal.id()));
    }

    private HireUMessageEntity latestTextMessage(Long id) {
        return messages.selectOne(Wrappers.<HireUMessageEntity>lambdaQuery()
                .eq(HireUMessageEntity::getConversationId, id)
                .in(HireUMessageEntity::getMessageType, HireUMessageType.TEXT.name(), HireUMessageType.GREETING.name())
                .orderByDesc(HireUMessageEntity::getId).last("LIMIT 1"));
    }

    private boolean actionsUnlocked(HireUConversationEntity conversation) {
        return !"LOCKED".equals(conversation.getContactStatus()) || !"LOCKED".equals(conversation.getResumeStatus());
    }

    private void unlockActions(HireUConversationEntity conversation) {
        if ("LOCKED".equals(conversation.getContactStatus())) conversation.setContactStatus("AVAILABLE");
        if ("LOCKED".equals(conversation.getResumeStatus())) conversation.setResumeStatus("AVAILABLE");
    }

    private void requireActionAvailable(AccountPrincipal principal, HireUConversationEntity conversation, String status) {
        requireActive(conversation);
        if (!actionsUnlocked(conversation) || !"AVAILABLE".equals(status)) {
            throw bad("该操作需要双方先完成互相回复，且当前没有待处理申请");
        }
    }

    private void requirePendingResponse(AccountPrincipal principal, HireUConversationEntity conversation,
                                        String status, Long requestedBy) {
        requireActive(conversation);
        if (!actionsUnlocked(conversation) || !"PENDING".equals(status)
                || Objects.equals(requestedBy, principal.id())) {
            throw bad("当前没有等待你确认的申请");
        }
    }

    private Map<Long, HireUMessageEntity> latestByConversation(List<Long> ids, boolean spokenOnly) {
        if (ids.isEmpty()) return Map.of();
        return messages.selectLatestByConversationIds(ids, spokenOnly).stream()
                .collect(Collectors.toMap(HireUMessageEntity::getConversationId, Function.identity()));
    }

    private ConversationListItem toListItem(AccountPrincipal principal, HireUConversationEntity conversation,
                                           AccountEntity peer, HireUJobEntity job, HireUMessageEntity latest,
                                           HireUMessageEntity latestSpoken) {
        return new ConversationListItem(conversation.getId(), conversation.getStatus(), conversation.getJobId(),
                job == null ? "已删除岗位" : job.getTitle(), peer == null ? null : peer.getId(),
                peer == null ? "账号已不可用" : peer.getNickname(), avatarUrl(conversation, peer), conversation.getContactStatus(),
                conversation.getResumeStatus(), latest == null ? "" : latest.getContent(),
                conversation.getUpdatedAt(), canSendText(principal, conversation, latestSpoken));
    }

    private ConversationView toView(AccountPrincipal principal, HireUConversationEntity conversation) {
        return toView(principal, conversation, null);
    }

    private ConversationView toView(AccountPrincipal principal, HireUConversationEntity conversation,
                                    Long afterMessageId) {
        boolean hr = principal.role() == AccountRole.HR;
        Long peerId = counterpartId(principal, conversation);
        AccountEntity candidate = accounts.selectById(conversation.getCandidateAccountId());
        AccountEntity owner = accounts.selectById(conversation.getHrAccountId());
        AccountEntity peer = hr ? candidate : owner;
        var messageFilter = Wrappers.<HireUMessageEntity>lambdaQuery()
                .eq(HireUMessageEntity::getConversationId, conversation.getId())
                .gt(afterMessageId != null, HireUMessageEntity::getId, afterMessageId)
                .orderByAsc(HireUMessageEntity::getId);
        List<ConversationMessageView> history = messages.selectList(messageFilter)
                .stream().map(message -> new ConversationMessageView(message.getId(), message.getSenderAccountId(),
                        message.getMessageType(), message.getContent(), message.getCreatedAt())).toList();
        ContactView contacts = "SHARED".equals(conversation.getContactStatus()) && candidate != null && owner != null
                ? new ContactView(candidate.getPhone(), candidate.getWechat(), owner.getPhone(), owner.getWechat()) : null;
        OnlineResumeView resume = hr ? resumes.getVisibleForConversation(principal, conversation.getCandidateAccountId()) : null;
        HireUMessageEntity latestSpoken = "ACTIVE".equals(conversation.getStatus())
                ? latestTextMessage(conversation.getId()) : null;
        return new ConversationView(conversation.getId(), conversation.getStatus(), peerId,
                hr ? AccountRole.CANDIDATE.name() : AccountRole.HR.name(),
                peer == null ? "账号已不可用" : peer.getNickname(), avatarUrl(conversation, peer), conversation.getContactStatus(),
                conversation.getContactRequestedBy(), conversation.getResumeStatus(), conversation.getResumeRequestedBy(),
                actionsUnlocked(conversation), canSendText(principal, conversation, latestSpoken),
                actionMessage(principal, conversation), toJobView(conversation.getJobId(), owner), resume, contacts, history);
    }

    private String actionMessage(AccountPrincipal principal, HireUConversationEntity conversation) {
        if ("DECLINED_PENDING".equals(conversation.getStatus())) {
            return Objects.equals(principal.id(), conversation.getDeclinedBy())
                    ? "已通知对方不感兴趣，等待对方确认。" : "对方表示暂时不感兴趣，请确认结束沟通。";
        }
        if ("CLOSED".equals(conversation.getStatus())) return "该沟通已结束。";
        return null;
    }

    private JobView toJobView(Long id, AccountEntity hr) {
        HireUJobEntity job = jobs.selectById(id);
        if (job == null) throw new BusinessException(ErrorCode.NOT_FOUND, "岗位不存在");
        List<String> tags = json.readValue(job.getSkillTagsJson(), new TypeReference<>() {});
        return new JobView(job.getId(), job.getTitle(), job.getEmploymentType(), job.getCity(),
                job.isSalaryNegotiable(), job.getSalaryMin(), job.getSalaryMax(), job.getExperienceLevel(),
                job.getEducationLevel(), tags, job.getDescription(), hr == null ? "HR" : hr.getNickname(),
                job.getStatus(), job.getCreatedAt(), job.getUpdatedAt());
    }

    private Long counterpartId(AccountPrincipal principal, HireUConversationEntity conversation) {
        return principal.role() == AccountRole.HR
                ? conversation.getCandidateAccountId() : conversation.getHrAccountId();
    }

    private String avatarUrl(HireUConversationEntity conversation, AccountEntity peer) {
        return peer == null || peer.getAvatarKey() == null ? null
                : "/api/hireu/conversations/" + conversation.getId() + "/avatar";
    }

    private boolean hasContact(AccountEntity account) {
        return StringUtils.hasText(account.getPhone()) || StringUtils.hasText(account.getWechat());
    }

    private String greeting(AccountEntity account, String fallback) {
        return account != null && StringUtils.hasText(account.getGreetingMessage())
                ? account.getGreetingMessage().trim() : fallback;
    }

    private void addMessage(HireUConversationEntity conversation, Long senderId,
                           HireUMessageType type, String content) {
        HireUMessageEntity message = new HireUMessageEntity();
        message.setConversationId(conversation.getId());
        message.setSenderAccountId(senderId);
        message.setMessageType(type.name());
        message.setContent(content);
        message.setCreatedAt(LocalDateTime.now());
        if (messages.insert(message) != 1) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存沟通消息失败");
        conversation.setUpdatedAt(message.getCreatedAt());
        if (conversations.updateById(conversation) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新沟通状态失败");
        }
    }

    private void saveResumeSnapshot(HireUConversationEntity conversation, OnlineResumeView resume) {
        conversation.setResumeSnapshotJson(json.writeValueAsString(resume));
    }

    private void update(HireUConversationEntity conversation) {
        conversation.setUpdatedAt(LocalDateTime.now());
        if (conversations.updateById(conversation) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新沟通状态失败");
        }
    }

    private static BusinessException bad(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST, message);
    }
}
