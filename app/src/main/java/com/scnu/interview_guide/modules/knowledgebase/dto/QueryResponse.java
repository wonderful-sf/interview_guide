package com.scnu.interview_guide.modules.knowledgebase.dto;

/** 沿用原项目协议：首个知识库为主标识，名称按选择顺序拼接。 */
public record QueryResponse(String answer, Long knowledgeBaseId, String knowledgeBaseName) {}
