package com.scnu.interview_guide.modules.knowledgebase.service;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** 向量任务开关与失联恢复阈值；单次模型调用超时仍由 Embedding 客户端配置。 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "app.knowledge-base.vectorization")
public class KnowledgeBaseVectorizationProperties {
    private boolean enabled = true;
    private Duration pendingTimeout = Duration.ofMinutes(5);
    private Duration processingTimeout = Duration.ofMinutes(5);
    @Min(1)
    private int maxRecoveries = 3;

    /** 恢复阈值必须长于每分钟心跳，避免持续误回收。 */
    @AssertTrue(message = "向量任务失联阈值必须大于一分钟")
    public boolean isTimeoutsValid() {
        return pendingTimeout != null && pendingTimeout.compareTo(Duration.ofMinutes(1)) > 0
                && processingTimeout != null && processingTimeout.compareTo(Duration.ofMinutes(1)) > 0;
    }
}
