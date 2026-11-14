package com.scnu.interview_guide.modules.interviewschedule.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 面试邀约解析结果
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class ParseResponse {

    private Boolean success;

    private CreateInterviewRequest data;

    private String parseMethod; // ai；解析失败时使用 none

    private String log;
}
