package com.scnu.interview_guide.modules.knowledgebase.dto;

/** 提问功能尚未接入，提问次数为零；访问数沿用原项目上传/重复上传的计数语义。 */
public record KnowledgeBaseStatsDTO(long totalCount, long totalQuestionCount, long totalAccessCount,
                                   long completedCount, long processingCount) {}
