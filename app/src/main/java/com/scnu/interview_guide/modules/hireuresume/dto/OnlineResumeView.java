package com.scnu.interview_guide.modules.hireuresume.dto;

import com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record OnlineResumeView(
        Long id,
        Long candidateAccountId,
        String nickname,
        String avatarUrl,
        String fullName,
        ResumeGender gender,
        Integer age,
        List<String> jobIntentions,
        List<String> skillTags,
        List<OnlineResumeRequest.WorkExperience> workExperiences,
        List<OnlineResumeRequest.ProjectExperience> projectExperiences,
        List<OnlineResumeRequest.EducationExperience> educationExperiences,
        boolean isPublic,
        LocalDateTime updatedAt) {}
