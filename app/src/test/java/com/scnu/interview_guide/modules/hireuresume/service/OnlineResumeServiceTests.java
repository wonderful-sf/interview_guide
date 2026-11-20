package com.scnu.interview_guide.modules.hireuresume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest;
import com.scnu.interview_guide.modules.hireuresume.entity.OnlineResumeEntity;
import com.scnu.interview_guide.modules.hireuresume.mapper.OnlineResumeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OnlineResumeServiceTests {
    @Mock OnlineResumeMapper resumes;
    @Mock AccountMapper accounts;
    private OnlineResumeService service;
    private AccountEntity candidate;

    @BeforeEach
    void setUp() {
        service = new OnlineResumeService(resumes, accounts, new ObjectMapper());
        candidate = new AccountEntity();
        candidate.setId(12L);
        candidate.setRole(AccountRole.CANDIDATE);
        candidate.setEnabled(true);
        candidate.setNickname("用户faj");
    }

    @Test
    void savedResumeDefaultsToPublicAndKeepsStructuredSections() {
        when(resumes.selectOne(any())).thenReturn(null);
        when(accounts.selectById(12L)).thenReturn(candidate);
        when(resumes.insert(any(OnlineResumeEntity.class))).thenAnswer(invocation -> {
            ((OnlineResumeEntity) invocation.getArgument(0)).setId(31L);
            return 1;
        });

        var result = service.save(new AccountPrincipal(12L, AccountRole.CANDIDATE, 0), request());

        assertThat(result.id()).isEqualTo(31L);
        assertThat(result.isPublic()).isTrue();
        assertThat(result.jobIntentions()).containsExactly("Java 后端开发");
        assertThat(result.workExperiences()).hasSize(1);
        assertThat(result.educationExperiences()).hasSize(1);
    }

    @Test
    void cannotSaveResumeWithoutAJobIntention() {
        var request = new OnlineResumeRequest("小帆", null, null, List.of(), List.of(),
                List.of(), List.of(), List.of(), true);

        assertThatThrownBy(() -> service.save(new AccountPrincipal(12L, AccountRole.CANDIDATE, 0), request))
                .isInstanceOf(BusinessException.class)
                .hasMessage("请至少填写一个求职意向");

        verify(resumes, never()).insert(any(OnlineResumeEntity.class));
    }

    @Test
    void hrCannotReadAResumeThatTheCandidateMadePrivate() {
        OnlineResumeEntity resume = new OnlineResumeEntity();
        resume.setCandidateAccountId(12L);
        resume.setPublicResume(false);
        when(resumes.selectOne(any())).thenReturn(resume);

        assertThatThrownBy(() -> service.getPublicForHr(new AccountPrincipal(5L, AccountRole.HR, 0), 12L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("在线简历不存在或未公开");
    }

    private OnlineResumeRequest request() {
        return new OnlineResumeRequest(" 小帆 ", null, 26, List.of(" Java 后端开发 "), List.of(" Java "),
                List.of(new OnlineResumeRequest.WorkExperience("甲公司", "后端工程师", null, null,
                        true, "负责服务开发")), List.of(),
                List.of(new OnlineResumeRequest.EducationExperience("华南师范大学", "计算机", "本科", null, null)), true);
    }
}
