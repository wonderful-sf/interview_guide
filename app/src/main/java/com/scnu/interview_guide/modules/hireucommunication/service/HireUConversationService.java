package com.scnu.interview_guide.modules.hireucommunication.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConsentRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.RespondResumeRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.ContactView;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationListItem;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationMessageView;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationView;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUConversationEntity;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUMessageEntity;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUSharedResumeFileEntity;
import com.scnu.interview_guide.modules.hireucommunication.enums.HireUMessageType;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUConversationMapper;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUMessageMapper;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUSharedResumeFileMapper;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.entity.HireUJobEntity;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.mapper.HireUJobMapper;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HireUConversationService {
    private static final int MAX_CONVERSATIONS = 200;
    private static final String LEGACY_RESUME_FILENAME = "HireU在线简历.pdf";
    private static final String DEFAULT_HR_GREETING = "你好，我看了你的在线简历，想和你聊聊这个岗位。";
    private static final String DEFAULT_CANDIDATE_GREETING = "你好，我对这个岗位感兴趣，希望进一步沟通。";
    private final HireUConversationMapper conversations;
    private final HireUMessageMapper messages;
    private final HireUJobMapper jobs;
    private final AccountMapper accounts;
    private final OnlineResumeService resumes;
    private final ResumePersistenceService uploadedResumes;
    private final HireUSharedResumeFileMapper sharedResumeFiles;
    private final FileStorageService storage;
    private final TransactionTemplate transactions;
    private final PdfExportService pdf;
    private final ObjectMapper json;

    /** 求职者从已发布岗位发起沟通，并将个人招呼语作为第一条消息。 */
    @Transactional
    public Long startForCandidate(AccountPrincipal candidate, Long jobId) {
        HireUJobEntity job = requirePublishedJob(jobId);
        AccountEntity hr = requireActiveHr(job.getHrAccountId());
        HireUConversationEntity existing = findByCandidateJob(candidate.id(), jobId);
        if (existing != null) return existing.getId();

        LocalDateTime now = LocalDateTime.now();
        int inserted = conversations.insertIfAbsent(candidate.id(), hr.getId(), jobId, now);
        HireUConversationEntity conversation = findByCandidateJob(candidate.id(), jobId);
        if (conversation == null) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "创建沟通失败");
        if (inserted == 1) addMessage(conversation, candidate.id(), HireUMessageType.GREETING,
                greeting(accounts.selectById(candidate.id()), DEFAULT_CANDIDATE_GREETING));
        return conversation.getId();
    }

    /** HR 从公开简历发起沟通，必须选择自己已发布的岗位。 */
    @Transactional
    public Long startForHr(AccountPrincipal hr, Long candidateId, Long jobId) {
        return startForHr(hr.id(), candidateId, jobId, null).conversationId();
    }

    /**
     * HR 发起沟通并可定制首条招呼语；已有会话直接复用，不覆写也不重复发消息。
     */
    @Transactional
    public StartedConversation startForHr(Long hrAccountId, Long candidateId, Long jobId, String greeting) {
        AccountEntity hr = requireActiveHr(hrAccountId);
        AccountEntity candidate = requireActiveCandidate(candidateId);
        OnlineResumeView resume = resumes.getPublicForHr(candidateId);
        HireUJobEntity job = requirePublishedJob(jobId);
        if (!Objects.equals(job.getHrAccountId(), hrAccountId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "请选择自己发布的岗位");
        }
        HireUConversationEntity existing = findByCandidateJob(candidateId, jobId);
        if (existing != null) return started(existing, true, candidate, resume, job);

        int inserted = conversations.insertIfAbsent(candidateId, hrAccountId, jobId, LocalDateTime.now());
        HireUConversationEntity conversation = findByCandidateJob(candidateId, jobId);
        if (conversation == null) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "创建沟通失败");
        if (inserted == 1) addMessage(conversation, hrAccountId, HireUMessageType.GREETING,
                StringUtils.hasText(greeting) ? greeting.trim() : greeting(hr, DEFAULT_HR_GREETING));
        return started(conversation, inserted != 1, candidate, resume, job);
    }

    /** 批量返回当前求职者已沟通过的岗位及会话编号，不涉及其他求职者。 */
    public Map<Long, Long> findConversationIdsByJob(Long candidateId, Collection<Long> jobIds) {
        if (jobIds.isEmpty()) return Map.of();
        return conversations.selectList(Wrappers.<HireUConversationEntity>lambdaQuery()
                        .select(HireUConversationEntity::getId, HireUConversationEntity::getJobId)
                        .eq(HireUConversationEntity::getCandidateAccountId, candidateId)
                        .in(HireUConversationEntity::getJobId, jobIds)).stream()
                .collect(Collectors.toMap(HireUConversationEntity::getJobId, HireUConversationEntity::getId));
    }

    /** 批量返回当前 HR 与候选人的会话，按候选人再按岗位分组，不泄露其他 HR 的记录。 */
    public Map<Long, Map<Long, ConversationBrief>> findByHrAndCandidates(Long hrId, Collection<Long> candidateIds) {
        if (candidateIds.isEmpty()) return Map.of();
        return conversations.selectList(Wrappers.<HireUConversationEntity>lambdaQuery()
                        .select(HireUConversationEntity::getId, HireUConversationEntity::getStatus,
                                HireUConversationEntity::getJobId, HireUConversationEntity::getCandidateAccountId)
                        .eq(HireUConversationEntity::getHrAccountId, hrId)
                        .in(HireUConversationEntity::getCandidateAccountId, candidateIds)).stream()
                .collect(Collectors.groupingBy(HireUConversationEntity::getCandidateAccountId,
                        Collectors.toMap(HireUConversationEntity::getJobId,
                                item -> new ConversationBrief(item.getId(), item.getStatus()))));
    }

    public record ConversationBrief(Long conversationId, String status) {}

    private StartedConversation started(HireUConversationEntity conversation, boolean reused,
                                        AccountEntity candidate, OnlineResumeView resume, HireUJobEntity job) {
        // 与搜索和确认卡保持一致：优先展示简历姓名，再回退账号昵称。
        String name = StringUtils.hasText(resume.fullName()) ? resume.fullName() : candidate.getNickname();
        return new StartedConversation(conversation.getId(), reused, conversation.getStatus(),
                name, job.getTitle());
    }

    public record StartedConversation(Long conversationId, boolean reused, String status,
                                      String candidateName, String jobTitle) {}

    /** 返回当前 HR 或求职者最近的会话，包含已结束会话。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ConversationListItem> list(AccountPrincipal principal) {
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
                recent.stream().filter(this::awaitingFirstReply)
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

    /** 首次回复前发起方需要等待，双方都发过消息后可连续发送。 */
    @Transactional
    public ConversationView sendMessage(AccountPrincipal principal, Long conversationId, String content) {
        HireUConversationEntity conversation = requireConversation(principal, conversationId, true);
        requireActive(conversation);
        HireUMessageEntity previous = latestTextWhileAwaitingReply(conversation);
        if (!canSendText(principal, conversation, previous)) {
            throw bad("请等待对方首次回复后再继续发送");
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

    /** HR 在完成双向沟通后申请求职者发送简历文件。 */
    @Transactional
    public ConversationView requestResume(AccountPrincipal hr, Long id) {
        HireUConversationEntity conversation = requireConversation(hr, id, true);
        requireActionAvailable(hr, conversation, conversation.getResumeStatus());
        conversation.setResumeStatus("PENDING");
        conversation.setResumeRequestedBy(hr.id());
        update(conversation);
        addMessage(conversation, hr.id(), HireUMessageType.RESUME_REQUEST, "申请接收简历文件");
        return toView(hr, conversation);
    }

    /** 求职者选定文件后接受申请，也可以直接拒绝。 */
    public ConversationView respondResume(AccountPrincipal candidate, Long id, RespondResumeRequest request) {
        if (request.accepted()) return sendResume(candidate, id, request.resumeId(), true);
        return transactions.execute(status -> {
            HireUConversationEntity conversation = requireResumeSend(candidate, id, true, true);
            conversation.setResumeStatus("AVAILABLE");
            conversation.setResumeRequestedBy(null);
            addMessage(conversation, candidate.id(), HireUMessageType.RESUME_DECLINED, "暂不分享简历文件");
            return toView(candidate, conversation);
        });
    }

    /** 求职者主动发送本人在简历管理中上传的原文件。 */
    public ConversationView shareResume(AccountPrincipal candidate, Long id, Long resumeId) {
        return sendResume(candidate, id, resumeId, false);
    }

    /** 在事务外读取原文件，再锁定对话复查状态并一起保存文件和消息。 */
    private ConversationView sendResume(AccountPrincipal candidate, Long id, Long resumeId, boolean responding) {
        if (resumeId == null) throw bad("请选择要发送的简历文件");
        requireResumeSend(candidate, id, responding, false);
        var resume = uploadedResumes.requireOwned(candidate.id(), resumeId);
        byte[] contents = storage.downloadFile(resume.getStorageKey());
        String originalName = StringUtils.getFilename(resume.getOriginalFilename().replace('\\', '/'));
        String safeName = originalName.replaceAll("\\p{Cntrl}", "").strip();
        String filename = safeName.isEmpty() ? "简历文件" : safeName;
        return transactions.execute(status -> {
            HireUConversationEntity conversation = requireResumeSend(candidate, id, responding, true);
            uploadedResumes.requireOwned(candidate.id(), resumeId);
            var file = new HireUSharedResumeFileEntity();
            file.setConversationId(id);
            file.setFilename(filename);
            file.setContents(contents);
            if (sharedResumeFiles.insert(file) != 1) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存简历附件失败");
            }
            conversation.setResumeStatus("SHARED");
            conversation.setResumeRequestedBy(null);
            HireUMessageType event = responding ? HireUMessageType.RESUME_ACCEPTED : HireUMessageType.RESUME_SHARED;
            addMessage(conversation, candidate.id(), event, "已发送简历文件 " + filename);
            return toView(candidate, conversation);
        });
    }

    private HireUConversationEntity requireResumeSend(AccountPrincipal candidate, Long id, boolean responding, boolean lock) {
        HireUConversationEntity conversation = requireConversation(candidate, id, lock);
        if (responding) {
            requirePendingResponse(candidate, conversation, conversation.getResumeStatus(), conversation.getResumeRequestedBy());
        } else {
            requireActionAvailable(candidate, conversation, conversation.getResumeStatus());
        }
        return conversation;
    }

    /** 仅对话所属 HR 可下载，兼容历史对话中已分享的在线简历。 */
    public SharedResumeDownload downloadSharedResume(AccountPrincipal hr, Long id) {
        HireUConversationEntity conversation = requireConversation(hr, id, false);
        if (!"SHARED".equals(conversation.getResumeStatus()) || !actionsUnlocked(conversation)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "求职者尚未发送简历");
        }
        var file = sharedResumeFiles.selectById(id);
        if (file != null) return new SharedResumeDownload(file.getFilename(), file.getContents(), false);
        if (conversation.getResumeSnapshotJson() == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "简历附件不存在");
        }
        OnlineResumeView snapshot = json.readValue(conversation.getResumeSnapshotJson(), OnlineResumeView.class);
        return new SharedResumeDownload(LEGACY_RESUME_FILENAME, pdf.exportOnlineResume(snapshot), true);
    }

    public record SharedResumeDownload(String filename, byte[] contents, boolean legacyPdf) {}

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

    private void requireActive(HireUConversationEntity conversation) {
        if (!"ACTIVE".equals(conversation.getStatus())) throw bad("该会话当前不可发送消息");
        requireActiveAccount(conversation.getCandidateAccountId());
        requireActiveAccount(conversation.getHrAccountId());
    }

    private boolean canSendText(AccountPrincipal principal, HireUConversationEntity conversation,
                                HireUMessageEntity latestSpoken) {
        return "ACTIVE".equals(conversation.getStatus())
                && (actionsUnlocked(conversation)
                    || latestSpoken == null
                    || !Objects.equals(latestSpoken.getSenderAccountId(), principal.id()));
    }

    /** 双方回复后沿用已持久化的解锁状态。 */
    private boolean awaitingFirstReply(HireUConversationEntity conversation) {
        return "ACTIVE".equals(conversation.getStatus()) && !actionsUnlocked(conversation);
    }

    private HireUMessageEntity latestTextWhileAwaitingReply(HireUConversationEntity conversation) {
        if (!awaitingFirstReply(conversation)) return null;
        return messages.selectOne(Wrappers.<HireUMessageEntity>lambdaQuery()
                .eq(HireUMessageEntity::getConversationId, conversation.getId())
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
        OnlineResumeView resume = hr ? resumes.getVisibleForConversation(conversation.getCandidateAccountId()) : null;
        HireUMessageEntity latestSpoken = latestTextWhileAwaitingReply(conversation);
        return new ConversationView(conversation.getId(), conversation.getStatus(), peerId,
                hr ? AccountRole.CANDIDATE.name() : AccountRole.HR.name(),
                peer == null ? "账号已不可用" : peer.getNickname(), avatarUrl(conversation, peer), conversation.getContactStatus(),
                conversation.getContactRequestedBy(), conversation.getResumeStatus(), conversation.getResumeRequestedBy(),
                sharedResumeFilename(conversation),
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

    private String sharedResumeFilename(HireUConversationEntity conversation) {
        if (!"SHARED".equals(conversation.getResumeStatus())) return null;
        if (conversation.getResumeSnapshotJson() != null) return LEGACY_RESUME_FILENAME;
        return sharedResumeFiles.findFilename(conversation.getId());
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
