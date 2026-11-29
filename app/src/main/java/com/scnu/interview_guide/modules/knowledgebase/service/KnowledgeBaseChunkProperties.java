package com.scnu.interview_guide.modules.knowledgebase.service;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/** 传给 Python 的正文分块参数。 */
@Getter
@Setter
@Component
@Validated
@ConfigurationProperties(prefix = "app.knowledge-base.chunk")
public class KnowledgeBaseChunkProperties {

    /** 每块目标 token 数，并非字符数或模型输出维度。 */
    @Min(1)
    private int chunkSize = 800;

    /** 相邻块的目标重叠 token 数。 */
    @Min(0)
    private int chunkOverlap = 0;

    /** trim 后字符长度必须大于此值，分块才会被保留。 */
    @Min(0)
    private int minChunkLengthToEmbed = 5;

    /** 单个文档允许生成的最大块数。 */
    @Min(1)
    private int maxNumChunks = 10000;

    /** 重叠量必须小于分块大小。 */
    @AssertTrue(message = "chunk-overlap 必须小于 chunk-size")
    public boolean isChunkOverlapValid() {
        return chunkOverlap < chunkSize;
    }
}
