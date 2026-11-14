package com.scnu.interview_guide.modules.interviewschedule.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 面试邀约解析请求
 */
@Data
public class ParseRequest {

    @NotBlank(message = "文本不能为空")
    private String rawText;
}
