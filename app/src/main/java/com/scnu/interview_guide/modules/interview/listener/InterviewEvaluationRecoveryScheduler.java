package com.scnu.interview_guide.modules.interview.listener;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.interview.service.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class InterviewEvaluationRecoveryScheduler {
    private final InterviewPersistenceService persistence;
    private final EvaluateStreamProducer producer;
    private final InterviewEvaluationProperties properties;
    /** 补投超过阈值未续期的评估，最多恢复三次。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000, scheduler = "asyncTaskScheduler")
    public void recover() {
        if (!properties.isEnabled()) return;
        try {
            var now = LocalDateTime.now();
            persistence.recover(now.minus(properties.getPendingTimeout()), now.minus(properties.getProcessingTimeout()),
                    properties.getMaxRecoveries()).forEach(producer::sendEvaluateTask);
        } catch (RuntimeException e) { log.warn("评估恢复失败，下轮重试: {}", ErrorLogSanitizer.summarize(e)); }
    }
}
