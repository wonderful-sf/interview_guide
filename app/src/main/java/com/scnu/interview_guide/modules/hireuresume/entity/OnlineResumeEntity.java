package com.scnu.interview_guide.modules.hireuresume.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.scnu.interview_guide.modules.hireujob.mapper.JsonbStringTypeHandler;
import com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName(value = "hireu_candidate_resumes", autoResultMap = true)
public class OnlineResumeEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long candidateAccountId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String fullName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private ResumeGender gender;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer age;
    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String jobIntentions;
    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String skillTags;
    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String workExperiences;
    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String projectExperiences;
    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String educationExperiences;
    @TableField("is_public")
    private boolean publicResume;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
