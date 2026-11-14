package com.scnu.interview_guide.modules.interview.service;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.time.Duration;

@Data
@Component
@ConfigurationProperties(prefix = "app.interview.evaluation")
public class InterviewEvaluationProperties {
    private boolean enabled = true;
    private Duration pendingTimeout = Duration.ofMinutes(5);
    private Duration processingTimeout = Duration.ofMinutes(5);
    private int maxRecoveries = 3;
    private int batchSize = 6;
}
