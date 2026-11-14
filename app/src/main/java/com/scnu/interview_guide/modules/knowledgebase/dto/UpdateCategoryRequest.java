package com.scnu.interview_guide.modules.knowledgebase.dto;

import jakarta.validation.constraints.Size;

public record UpdateCategoryRequest(@Size(max = 100, message = "分类不能超过100个字符") String category) {}
