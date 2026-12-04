package com.scnu.interview_guide.modules.hireujob.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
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
    // 固定薪资改为面议时必须把两列真正写成 NULL，否则 V19 的薪资区间约束会拒绝整行更新。
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal salaryMin;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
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
