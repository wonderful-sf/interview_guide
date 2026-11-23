package com.scnu.interview_guide.infrastructure.ai;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.ai.python")
public class PythonAiProperties {
    private String baseUrl = "http://127.0.0.1:8001";
    private String serviceToken = "";
    private boolean modelTestEnabled;
    private boolean resumeAnalysisEnabled;
    private Duration connectTimeout = Duration.ofSeconds(3);
    private Duration modelTestTimeout = Duration.ofSeconds(10);
    private Duration resumeAnalysisTimeout = Duration.ofSeconds(180);
    private Duration textGenerationTimeout = Duration.ofSeconds(180);
    private Duration vectorTimeout = Duration.ofSeconds(180);
}
