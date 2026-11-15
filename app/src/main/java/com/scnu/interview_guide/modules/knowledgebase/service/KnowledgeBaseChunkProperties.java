package com.scnu.interview_guide.modules.knowledgebase.service;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;
import org.springframework.ai.transformer.splitter.TextSplitter;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/** 正文分块参数，默认值与原项目一致，仅使用 Spring AI 原生能力。 */
@Getter
@Setter
@Component
@Validated
@ConfigurationProperties(prefix = "app.knowledge-base.chunk")
public class KnowledgeBaseChunkProperties {

    /** 每块目标 token 数，并非字符数或模型输出维度。 */
    @Min(1)
    private int chunkSize = 800;

    /** 只有标点位置超过此字符位置时，才优先在标点后切分。 */
    @Min(1)
    private int minChunkSizeChars = 350;

    /** trim 后字符长度必须大于此值，分块才会被保留。 */
    @Min(0)
    private int minChunkLengthToEmbed = 5;

    /** 常规切分循环次数上限；框架随后会把剩余正文作为尾块保留。 */
    @Min(1)
    private int maxNumChunks = 10000;

    private boolean keepSeparator = true;

    @NotEmpty
    private List<@NotBlank @Pattern(regexp = "(?s).|\\\\n") String> punctuationMarks =
            List.of(".", "?", "!", "\\n", "。", "？", "！", "；");

    @NotBlank
    private String strategyVersion = "token-v1";

    /** 使用同一个构造入口，保证服务与测试采用相同分块参数。 */
    public TextSplitter createTextSplitter() {
        return TokenTextSplitter.builder()
                .withChunkSize(chunkSize)
                .withMinChunkSizeChars(minChunkSizeChars)
                .withMinChunkLengthToEmbed(minChunkLengthToEmbed)
                .withMaxNumChunks(maxNumChunks)
                .withKeepSeparator(keepSeparator)
                .withPunctuationMarks(punctuationMarks.stream()
                        .map(mark -> "\\n".equals(mark) ? '\n' : mark.charAt(0)).toList())
                .build();
    }
}
