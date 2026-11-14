package com.scnu.interview_guide.modules.resume.service;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** 简历分析失联恢复参数；运行中的任务定期续期，防止误恢复。 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "app.resume.analysis")
public class ResumeAnalysisProperties {
    private boolean enabled = true;
    @NotNull
    private Duration pendingTimeout = Duration.ofMinutes(5);
    @NotNull
    private Duration processingTimeout = Duration.ofMinutes(5);
    @Min(1)
    private int maxRecoveries = 3;
}
