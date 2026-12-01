package com.scnu.interview_guide.modules.interviewschedule.dto;

import java.time.LocalDateTime;

/** 接收 Python 校验后的邀约时间与轮次。 */
public record InterviewParseDTO(
        String companyName,
        String position,
        LocalDateTime interviewTime,
        String interviewType,
        String meetingLink,
        Integer roundNumber,
        String interviewer,
        String notes
) {}
