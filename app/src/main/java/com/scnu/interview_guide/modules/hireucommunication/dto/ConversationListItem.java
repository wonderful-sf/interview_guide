package com.scnu.interview_guide.modules.hireucommunication.dto;

import java.time.LocalDateTime;

public record ConversationListItem(Long id, String status, Long jobId, String jobTitle,
                                   Long counterpartId, String counterpartNickname, String counterpartAvatarUrl,
                                   String contactStatus, String resumeStatus, String lastMessage,
                                   LocalDateTime updatedAt, boolean canSendMessage) {}
