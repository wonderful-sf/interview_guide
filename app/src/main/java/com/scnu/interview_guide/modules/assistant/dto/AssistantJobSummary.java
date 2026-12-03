package com.scnu.interview_guide.modules.assistant.dto;

import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;

import java.math.BigDecimal;
import java.util.List;

public record AssistantJobSummary(Long id, String title, String city, EmploymentType employmentType,
                                  boolean salaryNegotiable, BigDecimal salaryMin, BigDecimal salaryMax,
                                  List<String> skillTags) {
    public static AssistantJobSummary from(JobView job) {
        return new AssistantJobSummary(job.id(), job.title(), job.city(), job.employmentType(),
                job.salaryNegotiable(), job.salaryMin(), job.salaryMax(), job.skillTags());
    }
}
