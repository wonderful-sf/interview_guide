package com.scnu.interview_guide.modules.knowledgebase.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 同步问答：明确选择已完成向量化的知识库。 */
public record QueryRequest(
        @NotEmpty(message = "至少选择一个知识库")
        List<@NotNull(message = "知识库ID不能为空") @Positive(message = "知识库ID必须为正数") Long> knowledgeBaseIds,
        @NotBlank(message = "问题不能为空") @Size(max = 20000, message = "问题不能超过20000字符") String question) {}
