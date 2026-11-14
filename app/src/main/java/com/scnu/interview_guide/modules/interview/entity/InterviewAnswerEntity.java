package com.scnu.interview_guide.modules.interview.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

/** 每个会话的每道题只保存一条答案，暂存时覆盖。 */
@Data
@TableName("interview_answers")
public class InterviewAnswerEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionId;
    private Integer questionIndex;
    private String userAnswer;
    private Integer score;
    private String feedback;
    private String referenceAnswer;
    private String keyPointsJson;
    private LocalDateTime answeredAt;
}
