package com.scnu.interview_guide.modules.interviewschedule.dto;

/** 接收 AI 结构化结果，时间和轮次在转换为业务请求时统一规范化。 */
public record InterviewParseDTO(
        String companyName,
        String position,
        String interviewTime,
        String interviewType,
        String meetingLink,
        String roundNumber,
        String interviewer,
        String notes
) {}
