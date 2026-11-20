package com.scnu.interview_guide.modules.hireucommunication.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUConversationEntity;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUMessageEntity;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConsentRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.RespondResumeRequest;
import com.scnu.interview_guide.modules.hireucommunication.entity.HireUSharedResumeFileEntity;
import com.scnu.interview_guide.modules.hireucommunication.enums.HireUMessageType;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUConversationMapper;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUMessageMapper;
import com.scnu.interview_guide.modules.hireucommunication.mapper.HireUSharedResumeFileMapper;
import com.scnu.interview_guide.modules.hireujob.entity.HireUJobEntity;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.mapper.HireUJobMapper;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HireUConversationServiceTests {
    @Mock HireUConversationMapper conversations;
    @Mock HireUMessageMapper messages;
    @Mock HireUJobMapper jobs;
    @Mock AccountMapper accounts;
    @Mock OnlineResumeService resumes;
    @Mock ResumePersistenceService uploadedResumes;
    @Mock HireUSharedResumeFileMapper sharedResumeFiles;
    @Mock FileStorageService storage;
    @Mock TransactionTemplate transactions;
    @Mock PdfExportService pdf;

    private HireUConversationService service;
    private HireUConversationEntity conversation;
    private HireUMessageEntity candidateGreeting;

    @BeforeAll
    static void initializeMapperMetadata() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "unit-test");
        TableInfoHelper.initTableInfo(assistant, AccountEntity.class);
        TableInfoHelper.initTableInfo(assistant, HireUJobEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new HireUConversationService(conversations, messages, jobs, accounts, resumes,
                uploadedResumes, sharedResumeFiles, storage, transactions, pdf, new ObjectMapper());
        conversation = new HireUConversationEntity();
        conversation.setId(41L);
        conversation.setCandidateAccountId(12L);
        conversation.setHrAccountId(5L);
        conversation.setJobId(8L);
        conversation.setStatus("ACTIVE");
        conversation.setContactStatus("LOCKED");
        conversation.setResumeStatus("LOCKED");
        conversation.setCreatedAt(LocalDateTime.now());
        conversation.setUpdatedAt(LocalDateTime.now());

        candidateGreeting = new HireUMessageEntity();
        candidateGreeting.setId(101L);
        candidateGreeting.setConversationId(41L);
        candidateGreeting.setSenderAccountId(12L);
        candidateGreeting.setMessageType(HireUMessageType.GREETING.name());
        candidateGreeting.setContent("你好，我对这个岗位感兴趣。");
        candidateGreeting.setCreatedAt(LocalDateTime.now());
    }

    @Test
    void initiatorMustWaitForTheFirstReply() {
        when(conversations.selectOne(any())).thenReturn(conversation);
        when(messages.selectOne(any())).thenReturn(candidateGreeting);
        when(accounts.selectById(12L)).thenReturn(account(12L, AccountRole.CANDIDATE, "用户faj"));
        when(accounts.selectById(5L)).thenReturn(account(5L, AccountRole.HR, "用户hrhr"));

        assertThatThrownBy(() -> service.sendMessage(new AccountPrincipal(12L, AccountRole.CANDIDATE, 0),
                41L, "再补充一条"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请等待对方首次回复后再继续发送");

        verify(messages, never()).insert(any(HireUMessageEntity.class));
    }

    @Test
    void firstReplyKeepsSendingAvailableAndUnlocksContactAndResumeActions() {
        AccountEntity candidate = account(12L, AccountRole.CANDIDATE, "用户faj");
        AccountEntity hr = account(5L, AccountRole.HR, "用户hrhr");
        HireUJobEntity job = job();
        HireUMessageEntity hrReply = textMessage(102L, 5L, "你好，可以详细介绍一下经历吗？");
        when(conversations.selectOne(any())).thenReturn(conversation);
        when(messages.selectOne(any())).thenReturn(candidateGreeting);
        when(messages.insert(any(HireUMessageEntity.class))).thenReturn(1);
        when(messages.selectList(any())).thenReturn(List.of(candidateGreeting, hrReply));
        when(conversations.updateById(conversation)).thenReturn(1);
        when(accounts.selectById(12L)).thenReturn(candidate);
        when(accounts.selectById(5L)).thenReturn(hr);
        when(jobs.selectById(8L)).thenReturn(job);

        var result = service.sendMessage(new AccountPrincipal(5L, AccountRole.HR, 0), 41L, hrReply.getContent());

        assertThat(result.actionsUnlocked()).isTrue();
        assertThat(result.canSendMessage()).isTrue();
        assertThat(conversation.getContactStatus()).isEqualTo("AVAILABLE");
        assertThat(conversation.getResumeStatus()).isEqualTo("AVAILABLE");
    }

    @Test
    void privateContactsAreNeverReturnedBeforeExplicitExchange() {
        AccountEntity candidate = account(12L, AccountRole.CANDIDATE, "用户faj");
        candidate.setPhone("13800138000");
        AccountEntity hr = account(5L, AccountRole.HR, "用户hrhr");
        hr.setWechat("hr_wechat");
        when(conversations.selectOne(any())).thenReturn(conversation);
        when(messages.selectOne(any())).thenReturn(null);
        when(messages.selectList(any())).thenReturn(List.of());
        when(accounts.selectById(12L)).thenReturn(candidate);
        when(accounts.selectById(5L)).thenReturn(hr);
        when(jobs.selectById(8L)).thenReturn(job());

        var result = service.get(new AccountPrincipal(12L, AccountRole.CANDIDATE, 0), 41L, null);

        assertThat(result.contacts()).isNull();
        assertThat(result.counterpartResume()).isNull();
    }

    @Test
    void sharedResumePdfUsesTheConsentTimeSnapshot() {
        conversation.setResumeStatus("SHARED");
        conversation.setResumeSnapshotJson("""
                {"id":15,"candidateAccountId":12,"nickname":"用户faj","avatarUrl":null,
                 "fullName":"小帆分享时的姓名","gender":"UNDISCLOSED","age":26,
                 "jobIntentions":["Java工程师"],"skillTags":["Java"],"workExperiences":[],
                 "projectExperiences":[],"educationExperiences":[],"isPublic":true,"updatedAt":null}
                """);
        when(conversations.selectOne(any())).thenReturn(conversation);
        when(pdf.exportOnlineResume(any())).thenReturn(new byte[]{1, 2, 3});

        var exported = service.downloadSharedResume(new AccountPrincipal(5L, AccountRole.HR, 0), 41L);

        assertThat(exported.legacyPdf()).isTrue();
        assertThat(exported.filename()).isEqualTo("HireU在线简历.pdf");
        assertThat(exported.contents()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        org.mockito.ArgumentCaptor<com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView> snapshot =
                org.mockito.ArgumentCaptor.forClass(com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView.class);
        verify(pdf).exportOnlineResume(snapshot.capture());
        assertThat(snapshot.getValue().fullName()).isEqualTo("小帆分享时的姓名");
    }

    @Test
    void conversationListKeepsClosedConversations() {
        conversation.setStatus("CLOSED");
        when(conversations.selectList(any())).thenReturn(List.of(conversation));
        when(accounts.selectList(any())).thenReturn(List.of(account(5L, AccountRole.HR, "用户hrhr")));
        when(jobs.selectList(any())).thenReturn(List.of(job()));
        when(messages.selectLatestByConversationIds(List.of(41L), false))
                .thenReturn(List.of(textMessage(103L, 5L, "已确认结束沟通")));

        var result = service.list(new AccountPrincipal(12L, AccountRole.CANDIDATE, 0));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).status()).isEqualTo("CLOSED");
        assertThat(result.get(0).lastMessage()).isEqualTo("已确认结束沟通");
        assertThat(result.get(0).canSendMessage()).isFalse();
        verify(messages, never()).selectOne(any());
    }

    @Test
    void acceptingResumeRequestStoresTheSelectedUploadedFile() {
        conversation.setResumeStatus("PENDING");
        conversation.setResumeRequestedBy(5L);
        AccountEntity candidate = account(12L, AccountRole.CANDIDATE, "用户faj");
        AccountEntity hr = account(5L, AccountRole.HR, "用户hrhr");
        HireUMessageEntity hrReply = textMessage(102L, 5L, "你好");
        var originalResume = new ResumeEntity();
        originalResume.setOriginalFilename("后端简历.docx");
        originalResume.setStorageKey("resumes/test.docx");
        byte[] contents = { 5, 6, 7 };
        when(uploadedResumes.requireOwned(12L, 23L)).thenReturn(originalResume);
        when(storage.downloadFile("resumes/test.docx")).thenReturn(contents);
        when(transactions.execute(any())).thenAnswer(call ->
                call.<TransactionCallback<?>>getArgument(0).doInTransaction(new SimpleTransactionStatus()));
        when(sharedResumeFiles.insert(any(HireUSharedResumeFileEntity.class))).thenReturn(1);
        when(sharedResumeFiles.findFilename(41L)).thenReturn("后端简历.docx");
        when(conversations.selectOne(any())).thenReturn(conversation, conversation);
        when(conversations.updateById(conversation)).thenReturn(1, 1);
        when(messages.selectList(any())).thenReturn(List.of(candidateGreeting, hrReply));
        when(messages.insert(any(HireUMessageEntity.class))).thenReturn(1);
        when(accounts.selectById(12L)).thenReturn(candidate);
        when(accounts.selectById(5L)).thenReturn(hr);
        when(jobs.selectById(8L)).thenReturn(job());
        var sent = service.respondResume(new AccountPrincipal(12L, AccountRole.CANDIDATE, 0),
                41L, new RespondResumeRequest(true, 23L));

        assertThat(sent.resumeStatus()).isEqualTo("SHARED");
        assertThat(sent.sharedResumeFilename()).isEqualTo("后端简历.docx");
        var file = ArgumentCaptor.forClass(HireUSharedResumeFileEntity.class);
        verify(sharedResumeFiles).insert(file.capture());
        assertThat(file.getValue().getConversationId()).isEqualTo(41L);
        assertThat(file.getValue().getContents()).containsExactly(contents);
    }

    private AccountEntity account(Long id, AccountRole role, String nickname) {
        AccountEntity account = new AccountEntity();
        account.setId(id);
        account.setRole(role);
        account.setEnabled(true);
        account.setNickname(nickname);
        return account;
    }

    private HireUJobEntity job() {
        HireUJobEntity job = new HireUJobEntity();
        job.setId(8L);
        job.setHrAccountId(5L);
        job.setTitle("Java 后端开发工程师");
        job.setEmploymentType(EmploymentType.FULL_TIME);
        job.setCity("杭州");
        job.setSalaryNegotiable(true);
        job.setExperienceLevel(ExperienceLevel.UNLIMITED);
        job.setEducationLevel(EducationLevel.UNLIMITED);
        job.setSkillTagsJson("[]");
        job.setDescription("岗位描述");
        job.setStatus(JobStatus.PUBLISHED);
        return job;
    }

    private HireUMessageEntity textMessage(Long id, Long senderId, String content) {
        HireUMessageEntity message = new HireUMessageEntity();
        message.setId(id);
        message.setConversationId(41L);
        message.setSenderAccountId(senderId);
        message.setMessageType(HireUMessageType.TEXT.name());
        message.setContent(content);
        message.setCreatedAt(LocalDateTime.now());
        return message;
    }
}
