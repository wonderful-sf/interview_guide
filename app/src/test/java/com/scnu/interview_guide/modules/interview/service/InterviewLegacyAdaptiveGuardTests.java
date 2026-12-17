package com.scnu.interview_guide.modules.interview.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.redis.InterviewSessionCache;
import com.scnu.interview_guide.modules.auth.config.AuthProperties;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.interview.InterviewController;
import com.scnu.interview_guide.modules.interview.dto.AnswerRequest;
import com.scnu.interview_guide.modules.interview.entity.InterviewAnswerEntity;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.listener.EvaluateStreamProducer;
import com.scnu.interview_guide.modules.interview.mapper.InterviewAnswerMapper;
import com.scnu.interview_guide.modules.interview.mapper.InterviewSessionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 确保旧静态入口不能写入动态面试，也不会投递固定题评估。 */
class InterviewLegacyAdaptiveGuardTests {
    private static final String SESSION = "adaptive-legacy-test";
    private final InterviewSessionMapper sessions = mock(InterviewSessionMapper.class);
    private final InterviewAnswerMapper answers = mock(InterviewAnswerMapper.class);
    private final InterviewSessionCache cache = mock(InterviewSessionCache.class);
    private final InterviewPersistenceService persistence = new InterviewPersistenceService(
            sessions, answers, new ObjectMapper(), cache, mock(AuthProperties.class));
    private InterviewSessionEntity adaptive;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "adaptive-legacy-guard"),
                InterviewSessionEntity.class);
        adaptive = new InterviewSessionEntity();
        adaptive.setId(71L); adaptive.setSessionId(SESSION); adaptive.setMode("ADAPTIVE");
        adaptive.setStatus("IN_PROGRESS"); adaptive.setTotalQuestions(1); adaptive.setCurrentQuestionIndex(0);
        when(sessions.selectOne(any())).thenReturn(adaptive);
    }

    @Test
    void oldSubmitDraftAndCompleteRejectAdaptiveBeforeAnswerOrStatusWrites() {
        var answer = new AnswerRequest(0, "动态回答不得落入固定题答案表");

        assertAdaptiveRejected(() -> persistence.writeAnswer(SESSION, answer, true));
        assertAdaptiveRejected(() -> persistence.writeAnswer(SESSION, answer, false));
        assertAdaptiveRejected(() -> persistence.complete(SESSION));

        verifyNoAnswerWrites();
    }

    @Test
    void oldQuestionStartAndDeleteRejectAdaptiveWithoutMutation() {
        assertAdaptiveRejected(() -> persistence.start(SESSION));
        assertAdaptiveRejected(() -> persistence.delete(SESSION));

        verifyNoAnswerWrites();
        verify(sessions, never()).deleteById(anyLong());
        verifyNoInteractions(cache);
    }

    @Test
    void legacyControllerSubmitDraftAndCompletePropagateGuardWithoutQueueingEvaluation() {
        var producer = mock(EvaluateStreamProducer.class);
        var oldEntryPersistence = mock(InterviewPersistenceService.class);
        var rejected = new BusinessException(ErrorCode.BAD_REQUEST, "动态面试请使用动态面试接口");
        when(oldEntryPersistence.writeAnswer(eq(SESSION), any(AnswerRequest.class), anyBoolean())).thenThrow(rejected);
        when(oldEntryPersistence.complete(SESSION)).thenThrow(rejected);
        var sessionService = new InterviewSessionService(null, oldEntryPersistence, null, null, producer);
        var controller = new InterviewController(sessionService, null, oldEntryPersistence, null);
        var answer = new AnswerRequest(0, "动态回答");
        var account = new AccountPrincipal(7L, AccountRole.CANDIDATE, 0);

        assertThatThrownBy(() -> controller.submit(account, SESSION, answer)).isSameAs(rejected);
        assertThatThrownBy(() -> controller.draft(account, SESSION, answer)).isSameAs(rejected);
        assertThatThrownBy(() -> controller.complete(account, SESSION)).isSameAs(rejected);

        verify(producer, never()).sendEvaluateTask(SESSION);
    }

    private void assertAdaptiveRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(BusinessException.class)
                .hasMessage("动态面试请使用动态面试接口");
    }

    private void verifyNoAnswerWrites() {
        verify(sessions, never()).update(isNull(),
                ArgumentMatchers.<LambdaUpdateWrapper<InterviewSessionEntity>>any());
        verify(answers, never()).selectOne(any());
        verify(answers, never()).insert(any(InterviewAnswerEntity.class));
        verify(answers, never()).updateById(any(InterviewAnswerEntity.class));
    }
}
