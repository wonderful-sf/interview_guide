package com.scnu.interview_guide.modules.knowledgebase.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("knowledge_base_questions")
public class KnowledgeBaseQuestionEntity {
    @TableId(type=IdType.AUTO)
    private Long id;
    private Long knowledgeBaseId;
    private String skillId;
    private String difficulty;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String type;
    private String category;
    private String question;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String topicSummary;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String referenceAnswer;
    private String keyPointsJson;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String scoringRubric;
    private String followUpsJson;
    @TableField(updateStrategy=FieldStrategy.ALWAYS)
    private String sourceContext;
    private String kbContentHash;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
