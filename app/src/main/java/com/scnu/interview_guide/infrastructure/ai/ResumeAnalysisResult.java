package com.scnu.interview_guide.infrastructure.ai;

import java.util.List;

/** 评分引擎的结构化结果。分数使用包装类型，缺失字段可以和合法零分区分。 */
public record ResumeAnalysisResult(
        Integer overallScore,
        Scores scoreDetail,
        String summary,
        List<String> strengths,
        List<Advice> suggestions
) {
    public record Scores(Integer contentScore, Integer structureScore, Integer skillMatchScore,
                         Integer expressionScore, Integer projectScore) {}

    public record Advice(String category, String priority, String issue, String recommendation) {}
}
