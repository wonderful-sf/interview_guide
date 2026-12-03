package com.scnu.interview_guide.modules.assistant.dto;

import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;

import java.math.BigDecimal;
import java.util.List;

public record AssistantJobSummary(Long id, String title, String city, EmploymentType employmentType,
                                  boolean salaryNegotiable, BigDecimal salaryMin, BigDecimal salaryMax,
                                  List<String> skillTags, ExperienceLevel experienceLevel,
                                  EducationLevel educationLevel, String description) {
    public static AssistantJobSummary from(JobView job) {
        String description = job.description();
        int excerptEnd = description.offsetByCodePoints(0, Math.min(500, description.codePointCount(0, description.length())));
        return new AssistantJobSummary(job.id(), job.title(), job.city(), job.employmentType(),
                job.salaryNegotiable(), job.salaryMin(), job.salaryMax(), job.skillTags(),
                job.experienceLevel(), job.educationLevel(), description.substring(0, excerptEnd));
    }
}
