package com.scnu.interview_guide.modules.hireucommunication.dto;

import java.time.LocalDateTime;

public record ConversationMessageView(Long id, Long senderAccountId, String messageType,
                                      String content, LocalDateTime createdAt) {}
