package com.scnu.interview_guide.modules.knowledgebase.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/** 与原项目一致的改写、动态召回和历史窗口；绑定时拒绝非法检索参数。 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "app.ai.rag")
public class KnowledgeBaseQueryProperties {
    private boolean metricsEnabled = true;
    @Valid private Rewrite rewrite = new Rewrite();
    @Valid private Search search = new Search();
    @Valid private History history = new History();

    @Data
    public static class Rewrite {
        private boolean enabled = true;
    }

    @Data
    public static class Search {
        private boolean mergeOriginalQuery = false;
        @Min(1) @Max(12) private int shortQueryLength = 4;
        @Min(1) @Max(100) private int topkShort = 20;
        @Min(1) @Max(100) private int topkMedium = 12;
        @Min(1) @Max(100) private int topkLong = 8;
        @DecimalMin("0") @DecimalMax("1") private double minScoreShort = .25;
        @DecimalMin("0") @DecimalMax("1") private double minScoreDefault = .28;
    }

    @Data
    public static class History {
        private boolean enabled = true;
        @Min(0) @Max(10) private int maxMessages = 10;
    }
}
