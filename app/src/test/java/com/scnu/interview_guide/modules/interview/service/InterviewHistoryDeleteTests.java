package com.scnu.interview_guide.modules.interview.service;

import com.scnu.interview_guide.infrastructure.redis.InterviewSessionCache;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

/** 验证统一历史删除入口按模式分流，不将动态会话交给旧静态写入。 */
class InterviewHistoryDeleteTests {
    private final InterviewPersistenceService persistence = mock(InterviewPersistenceService.class);
    private final AdaptiveInterviewService adaptive = mock(AdaptiveInterviewService.class);
    private final InterviewSessionCache cache = mock(InterviewSessionCache.class);
    private final InterviewHistoryService history = new InterviewHistoryService(
            persistence, adaptive, cache, mock(PdfExportService.class));

    @Test
    void adaptiveDeletionUsesOwnerAndCleansCache() {
        var row = new InterviewSessionEntity(); row.setMode("ADAPTIVE");
        when(persistence.require("dynamic-test")).thenReturn(row);

        history.delete("dynamic-test", 7L);

        verify(adaptive).delete(7L, "dynamic-test");
        verify(persistence, never()).delete(anyString());
        verify(cache).evict("dynamic-test");
    }

    @Test
    void staticDeletionKeepsExistingPath() {
        var row = new InterviewSessionEntity(); row.setMode("STATIC");
        when(persistence.require("static-test")).thenReturn(row);

        history.delete("static-test", 7L);

        verify(persistence).delete("static-test");
        verifyNoInteractions(adaptive);
        verify(cache).evict("static-test");
    }
}
