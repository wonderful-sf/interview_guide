package com.scnu.interview_guide.modules.interview.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.infrastructure.redis.InterviewSessionCache;
import com.scnu.interview_guide.modules.auth.config.AuthProperties;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.mapper.InterviewAnswerMapper;
import com.scnu.interview_guide.modules.interview.mapper.InterviewSessionMapper;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InterviewStaticAdaptiveIsolationTests {
    private final InterviewSessionMapper sessions = mock(InterviewSessionMapper.class);
    private final InterviewSessionCache cache = mock(InterviewSessionCache.class);
    private final ResumePersistenceService resumes = mock(ResumePersistenceService.class);
    private final InterviewPersistenceService persistence = new InterviewPersistenceService(sessions,
            mock(InterviewAnswerMapper.class), new ObjectMapper(), cache, mock(AuthProperties.class));

    @BeforeEach void initTableMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "static-adaptive-isolation"),
                InterviewSessionEntity.class);
    }

    @Test void unfinishedQueryExcludesAdaptiveAndDeletingRows() {
        var staticSession = new InterviewSessionEntity();
        staticSession.setSessionId("static-session"); staticSession.setMode("STATIC");
        when(sessions.selectOne(ArgumentMatchers.<LambdaQueryWrapper<InterviewSessionEntity>>any()))
                .thenAnswer(call -> {
            LambdaQueryWrapper<InterviewSessionEntity> wrapper = call.getArgument(0);
            assertThat(wrapper.getSqlSegment()).contains("mode", "adaptive_turn_status");
            assertThat(wrapper.getParamNameValuePairs().values()).contains("ADAPTIVE", "DELETING");
            return staticSession;
        });

        Optional<InterviewSessionEntity> result = persistence.findUnfinished(9L);

        assertThat(result).contains(staticSession);
    }

    @Test void requestIdReplayCannotReturnAdaptiveSession() {
        var adaptive = new InterviewSessionEntity(); adaptive.setSessionId("dynamic-session");
        adaptive.setRequestId("same-request-0001"); adaptive.setAccountId(5L); adaptive.setMode("ADAPTIVE");
        when(sessions.selectOne(ArgumentMatchers.<LambdaQueryWrapper<InterviewSessionEntity>>any()))
                .thenReturn(adaptive);
        var service = new InterviewSessionService(null, persistence, null, cache, null);
        when(cache.withCreationLock(anyString(), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());

        assertThatThrownBy(() -> service.createAssistantSession(5L, "same-request-0001", () -> null))
                .isInstanceOf(com.scnu.interview_guide.common.exception.BusinessException.class);
    }

    @Test void unfinishedEndpointCannotReturnOnlyAdaptiveSession() {
        when(sessions.selectOne(ArgumentMatchers.<LambdaQueryWrapper<InterviewSessionEntity>>any()))
                .thenAnswer(call -> {
            LambdaQueryWrapper<InterviewSessionEntity> wrapper = call.getArgument(0);
            assertThat(wrapper.getSqlSegment()).contains("mode", "adaptive_turn_status");
            return null;
        });
        var service = new InterviewSessionService(null, persistence, resumes, cache, null);

        assertThatThrownBy(() -> service.unfinished(5L, 9L))
                .isInstanceOf(com.scnu.interview_guide.common.exception.BusinessException.class);
        verify(resumes).requireOwned(5L, 9L);
    }
}
