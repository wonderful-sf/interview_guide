package com.scnu.interview_guide.modules.knowledgebase.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;

/** 沿用原项目会话协议，消息额外返回状态，便于刷新后识别未完成回答。 */
public final class RagChatDTO {
    private RagChatDTO() {}
    public record CreateSessionRequest(
            @NotEmpty List<@NotNull @Positive Long> knowledgeBaseIds, @Size(max=255) String title) {}
    public record SendMessageRequest(@NotBlank @Size(max=20000) String question) {}
    public record UpdateTitleRequest(@NotBlank @Size(max=255) String title) {}
    public record UpdateKnowledgeBasesRequest(@NotEmpty List<@NotNull @Positive Long> knowledgeBaseIds) {}
    public record SessionDTO(Long id, String title, List<Long> knowledgeBaseIds, LocalDateTime createdAt) {}
    public record SessionListItemDTO(Long id, String title, Integer messageCount, List<String> knowledgeBaseNames,
                                     LocalDateTime updatedAt, Boolean isPinned) {}
    public record SessionDetailDTO(Long id, String title, List<KnowledgeBaseListItemDTO> knowledgeBases,
                                  List<MessageDTO> messages, LocalDateTime createdAt, LocalDateTime updatedAt) {}
    public record MessageDTO(Long id, String type, String content, LocalDateTime createdAt, String status) {}
}
