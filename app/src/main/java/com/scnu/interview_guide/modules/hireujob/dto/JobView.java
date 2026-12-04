package com.scnu.interview_guide.modules.hireujob.dto;

import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record JobView(
        Long id,
        String title,
        EmploymentType employmentType,
        String city,
        boolean salaryNegotiable,
        BigDecimal salaryMin,
        BigDecimal salaryMax,
        ExperienceLevel experienceLevel,
        EducationLevel educationLevel,
        List<String> skillTags,
        String description,
        String hrNickname,
        JobStatus status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        boolean communicated,
        Long conversationId) {

    /** 兼容 HR 侧岗位管理，不带求职者沟通信息。 */
    public JobView(Long id, String title, EmploymentType employmentType, String city,
                   boolean salaryNegotiable, BigDecimal salaryMin, BigDecimal salaryMax,
                   ExperienceLevel experienceLevel, EducationLevel educationLevel,
                   List<String> skillTags, String description, String hrNickname,
                   JobStatus status, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(id, title, employmentType, city, salaryNegotiable, salaryMin, salaryMax,
                experienceLevel, educationLevel, skillTags, description, hrNickname,
                status, createdAt, updatedAt, false, null);
    }

    /** 按当前求职者与该岗位的会话补齐已沟通标记。 */
    public JobView withConversation(Long conversationId) {
        return new JobView(id, title, employmentType, city, salaryNegotiable, salaryMin, salaryMax,
                experienceLevel, educationLevel, skillTags, description, hrNickname,
                status, createdAt, updatedAt, conversationId != null, conversationId);
    }
}
