package com.scnu.interview_guide.modules.knowledgebase.listener;

import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.knowledgebase.service.QuestionGenerationStateService;
import com.scnu.interview_guide.modules.knowledgebase.service.QuestionGenerationProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** 恢复数据库中的失联任务，重新投递当前执行代次。 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${app.ai.providers-enabled:false} || ${app.embedding.enabled:false}")
public class QuestionGenRecoveryScheduler {
    private final QuestionGenerationStateService tasks;
    private final QuestionGenStreamProducer producer;
    private final QuestionGenerationProperties properties;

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
        } catch (RuntimeException error) {
            log.warn("题目生成任务恢复失败，下轮重试: {}", ErrorLogSanitizer.summarize(error));
        }
    }
}
