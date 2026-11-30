package com.scnu.interview_guide.modules.assistant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class AssistantChatDTO {
    private AssistantChatDTO() {}

    public record Session(Long id, String title, int turnCount, LocalDateTime updatedAt) {}
    public record Detail(Session session, List<Turn> turns) {}
    public record Turn(int turnNumber, String question, String answer) {}
    public record Reply(Session session, Turn turn) {}
    public record RenameRequest(@NotBlank @Size(max = 80) String title) {}
    public record SendRequest(@NotBlank @Size(max = 4000) String question,
                              @NotNull @PositiveOrZero Integer expectedTurnCount) {}
}
