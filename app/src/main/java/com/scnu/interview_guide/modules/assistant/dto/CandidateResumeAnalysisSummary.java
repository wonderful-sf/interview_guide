package com.scnu.interview_guide.modules.assistant.dto;

import java.time.LocalDateTime;
import java.util.List;

/** 求职助手可读取的本人简历分析摘要，不包含简历正文或联系信息。 */
public record CandidateResumeAnalysisSummary(
        Long resumeId,
        String filename,
        String analyzeStatus,
        Integer overallScore,
        Integer contentScore,
        Integer structureScore,
        Integer skillMatchScore,
        Integer expressionScore,
        Integer projectScore,
        String summary,
        List<String> strengths,
        List<String> suggestions,
        LocalDateTime analyzedAt
) {}
