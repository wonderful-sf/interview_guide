package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResumeGradingServiceTests {
    private static final String JSON = """
            {"overallScore":0,"scoreDetail":{"contentScore":0,"structureScore":0,
            "skillMatchScore":0,"expressionScore":0,"projectScore":0},"summary":"需要完善",
            "strengths":[],"suggestions":[]}
            """;

    @Test
    void parsesJsonAndMarkdownIncludingValidZeroScore() {
        for (String output : List.of(JSON, "```json\n" + JSON + "\n```")) {
            var result = service(output).analyzeResume("合成简历正文", "test-attempt");
            assertThat(result.overallScore()).isZero();
            assertThat(result.originalText()).isEqualTo("合成简历正文");
        }
    }

    @Test
    void invalidJsonAndOutOfRangeScoresFailWithoutPersistableFakeAnalysis() {
        for (String output : List.of("not-json", JSON.replace("\"overallScore\":0", "\"overallScore\":101"),
                JSON.replace("\"scoreDetail\":{", "\"other\":{"))) {
            assertThatThrownBy(() -> service(output).analyzeResume("合成简历正文", "test-attempt"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_ANALYSIS_FAILED));
        }
    }

    @Test
    void blankInputIsRejectedBeforeCallingModel() {
        assertThatThrownBy(() -> service(JSON).analyzeResume(" ", "test-attempt"))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_PARSE_FAILED));
    }

    @Test
    void entityAddsOutputSchemaWithoutDuplicatingItInSystemPrompt() {
        AtomicReference<org.springframework.ai.chat.prompt.Prompt> captured = new AtomicReference<>();
        ChatModel model = prompt -> {
            captured.set(prompt);
            return new ChatResponse(List.of(new Generation(new AssistantMessage(JSON))));
        };
        service(model).analyzeResume("合成简历正文", "test-attempt");
        String contents = captured.get().getContents();
        assertThat(contents).contains("\"properties\"", "\"overallScore\"", "\"scoreDetail\"");
        assertThat(captured.get().getSystemMessage().getText()).doesNotContain("\"$schema\"", "# Output Format");
    }

    private ResumeGradingService service(String output) {
        ChatModel model = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(output))));
        return service(model);
    }

    private ResumeGradingService service(ChatModel model) {
        return new ResumeGradingService(ChatClient.create(model), new DefaultResourceLoader(),
                new PythonAiProperties(), null, null);
    }
}
