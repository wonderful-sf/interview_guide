package com.scnu.interview_guide.modules.interview.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CategoryDTO;
import jakarta.validation.constraints.*;
import java.util.List;

/** 与原前端保持一致的会话创建请求。 */
public record CreateInterviewRequest(
        String resumeText,
        @Min(3) @Max(20) int questionCount,
        Long resumeId,
        Boolean forceCreate,
        @NotBlank String skillId,
        String difficulty,
        List<CategoryDTO> customCategories,
        String jdText,
        @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestId,
        @JsonIgnore Boolean accountScoped
) {
    public CreateInterviewRequest {
        if (accountScoped == null) accountScoped = false;
    }

    public CreateInterviewRequest(String resumeText, int questionCount, Long resumeId, Boolean forceCreate,
                                  String skillId, String difficulty, List<CategoryDTO> customCategories,
                                  String jdText, String requestId) {
        this(resumeText, questionCount, resumeId, forceCreate, skillId, difficulty, customCategories,
                jdText, requestId, false);
    }
}
