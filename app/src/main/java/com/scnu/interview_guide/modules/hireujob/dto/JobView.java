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
        LocalDateTime updatedAt) {
}
