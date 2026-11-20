package com.scnu.interview_guide.modules.hireujob.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.mapper.JsonbStringTypeHandler;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "hireu_jobs", autoResultMap = true)
public class HireUJobEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hrAccountId;
    private String title;
    private EmploymentType employmentType;
    private String city;
    private boolean salaryNegotiable;
    private BigDecimal salaryMin;
    private BigDecimal salaryMax;
    private ExperienceLevel experienceLevel;
    private EducationLevel educationLevel;
    @TableField(value = "skill_tags", typeHandler = JsonbStringTypeHandler.class)
    private String skillTagsJson;
    private String description;
    private JobStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}
