package com.scnu.interview_guide.modules.interview.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

/** 面试状态与报告的持久化记录，独立于 Redis 缓存。 */
@Data
@TableName("interview_sessions")
public class InterviewSessionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionId;
    private String requestId;
    private Long accountId;
    private Long resumeId;
    private String resumeText;
    private String skillId;
    private String difficulty;
    private String sourceType;
    private Long knowledgeBaseId;
    private String interviewCategory;
    private String mode;
    private String adaptiveStateJson;
    private String adaptiveReportJson;
    private Integer adaptiveTurn;
    private String adaptiveLastTurnId;
    private String adaptiveLastTurnResultJson;
    private String adaptiveTurnStatus;
    private String adaptiveClaimedTurnId;

    private Integer totalQuestions;
    private Integer currentQuestionIndex;
    private String questionsJson;
    private String status;
    private String evaluateStatus;
    private String evaluateError;
    private String evaluateAttemptId;
    private LocalDateTime evaluateUpdatedAt;
    private Integer evaluateRecoveryCount;
    private Integer overallScore;
    private String reportJson;
    private LocalDateTime createdAt;
    private LocalDateTime completedAt;
}
