package com.scnu.interview_guide.modules.interviewschedule.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.scnu.interview_guide.modules.interviewschedule.enums.InterviewStatus;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("interview_schedule")
public class InterviewScheduleEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String companyName;

    private String position;

    private LocalDateTime interviewTime;

    private String interviewType;

    private String meetingLink;

    private Integer roundNumber;

    private String interviewer;

    private String notes;

    private InterviewStatus status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
