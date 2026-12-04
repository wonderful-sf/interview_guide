package com.scnu.interview_guide.modules.assistant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public final class AssistantChatDTO {
    private AssistantChatDTO() {}

    public record Session(Long id, String title, int turnCount, LocalDateTime updatedAt) {}
    public record Detail(Session session, List<Turn> turns, PendingInterrupt pendingInterrupt) {}
    public record Turn(int turnNumber, String question, String answer, String intent, List<Card> cards) {}
    public record Card(String type, String title, String subtitle, String summary, String url,
                       String actionLabel, Map<String, Object> meta) {}
    public record PendingInterrupt(String actionType, String title, String summary, String question,
                                   int expectedTurnCount, Map<String, Object> payload) {}
    /** 求职助手使用 difficulty/questionCount，招聘助手使用 jobId/greeting。 */
    public record ConfirmRequest(@NotNull @Pattern(regexp = "confirm|cancel") String decision,
                                 @Pattern(regexp = "junior|mid|senior") String difficulty,
                                 @Min(3) @Max(12) Integer questionCount,
                                 Long jobId,
                                 @Size(max = 500) String greeting) {}
    public record Reply(Session session, Turn turn) {}
    public record RenameRequest(@NotBlank @Size(max = 80) String title) {}
    public record SendRequest(@NotBlank @Size(max = 4000) String question,
                              @NotNull @PositiveOrZero Integer expectedTurnCount) {}
}
