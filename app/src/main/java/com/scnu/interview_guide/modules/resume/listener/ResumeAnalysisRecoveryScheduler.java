package com.scnu.interview_guide.modules.resume.listener;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.resume.service.ResumeAnalysisProperties;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** 与原项目一致，单独负责数据库中长时间未更新的分析任务补投。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResumeAnalysisRecoveryScheduler {
    private final ResumePersistenceService persistenceService;
    private final AnalyzeStreamProducer producer;
    private final ResumeAnalysisProperties properties;

    /** 每分钟检查失联任务，达到恢复上限的任务不再投递。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000, scheduler = "asyncTaskScheduler")
    public void recoverStuckTasks() {
        if (!properties.isEnabled()) return;
        try {
            LocalDateTime now = LocalDateTime.now();
            for (Long id : persistenceService.recoverStaleAnalyses(
                    now.minus(properties.getPendingTimeout()), now.minus(properties.getProcessingTimeout()),
                    properties.getMaxRecoveries())) {
                producer.sendAnalyzeTask(id);
            }
        } catch (RuntimeException error) {
            log.warn("简历失联任务恢复失败，下轮重试: {}", ErrorLogSanitizer.summarize(error));
        }
    }
}
