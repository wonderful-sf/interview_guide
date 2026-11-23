package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.infrastructure.ai.ResumeAnalysisResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ResumeGradingServiceTests {
    private static final String JSON = """
            {"overallScore":0,"scoreDetail":{"contentScore":0,"structureScore":0,
            "skillMatchScore":0,"expressionScore":0,"projectScore":0},"summary":"需要完善",
            "strengths":[],"suggestions":[]}
            """;

    @Test
    void mapsPythonResponseIncludingValidZeroScore() {
        var result = service(JSON).analyzeResume("合成简历正文", "test-attempt");
        assertThat(result.overallScore()).isZero();
        assertThat(result.originalText()).isEqualTo("合成简历正文");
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
        var client = mock(PythonAiClient.class);
        assertThatThrownBy(() -> new ResumeGradingService(client).analyzeResume(" ", "test-attempt"))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_PARSE_FAILED));
        verifyNoInteractions(client);
    }

    @Test
    void remoteFailureRetainsRetryableBusinessError() {
        var client = mock(PythonAiClient.class);
        when(client.analyzeResume("合成简历正文", "test-attempt")).thenThrow(new IllegalStateException("upstream"));
        assertThatThrownBy(() -> new ResumeGradingService(client).analyzeResume("合成简历正文", "test-attempt"))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.RESUME_ANALYSIS_FAILED));
    }

    private ResumeGradingService service(String output) {
        var client = mock(PythonAiClient.class);
        var mapper = JsonMapper.builder().build();
        when(client.analyzeResume("合成简历正文", "test-attempt"))
                .thenAnswer(call -> mapper.readValue(output, ResumeAnalysisResult.class));
        return new ResumeGradingService(client);
    }
}
