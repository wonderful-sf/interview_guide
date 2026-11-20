package com.scnu.interview_guide.modules.knowledgebase.listener;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.knowledgebase.mapper.KnowledgeBaseVectorMapper;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorTaskService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorizationProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** 恢复数据库中的失联任务，并清理进程中断留下的临时向量。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${app.ai.providers-enabled:false} || ${app.embedding.enabled:false}")
public class VectorizeRecoveryScheduler {
    private final KnowledgeBaseVectorTaskService tasks;
    private final VectorizeStreamProducer producer;
    private final KnowledgeBaseVectorMapper vectors;
    private final KnowledgeBaseVectorizationProperties properties;

    /** 每分钟恢复，网络投递发生在任务事务提交后。 */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000, scheduler = "asyncTaskScheduler")
    public void recoverStuckTasks() {
        if (!properties.isEnabled()) return;
        try {
            var now = LocalDateTime.now();
            for (var task : tasks.recover(now.minus(properties.getPendingTimeout()),
                    now.minus(properties.getProcessingTimeout()), properties.getMaxRecoveries())) {
                producer.send(task, 0);
            }
            vectors.deleteAbandoned();
        } catch (RuntimeException error) {
            log.warn("向量任务恢复或清理失败，下轮重试: {}", ErrorLogSanitizer.summarize(error));
        }
    }
}
