package com.scnu.interview_guide.modules.knowledgebase.dto;

/** 发送给 Python 的历史消息，只承载角色与文本。 */
public record RagMessage(String role, String content) {}
