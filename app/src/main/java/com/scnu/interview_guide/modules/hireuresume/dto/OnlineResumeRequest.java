package com.scnu.interview_guide.modules.hireuresume.dto;

import com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

public record OnlineResumeRequest(
        @Size(max = 80) String fullName,
        ResumeGender gender,
        @Min(1) @Max(120) Integer age,
        @Size(min = 1, max = 20) List<@NotBlank @Size(max = 50) String> jobIntentions,
        @Size(max = 40) List<@NotBlank @Size(max = 50) String> skillTags,
        @Size(max = 30) List<@NotNull @Valid WorkExperience> workExperiences,
        @Size(max = 30) List<@NotNull @Valid ProjectExperience> projectExperiences,
        @Size(max = 20) List<@NotNull @Valid EducationExperience> educationExperiences,
        boolean isPublic) {

    public record WorkExperience(
            @NotBlank @Size(max = 120) String company,
            @NotBlank @Size(max = 120) String position,
            LocalDate startDate,
            LocalDate endDate,
            boolean current,
            @NotBlank @Size(max = 3000) String description) {}

    public record ProjectExperience(
            @NotBlank @Size(max = 120) String name,
            @Size(max = 120) String role,
            LocalDate startDate,
            LocalDate endDate,
            @Size(max = 30) List<@NotBlank @Size(max = 50) String> technologies,
            @NotBlank @Size(max = 3000) String description) {}

    public record EducationExperience(
            @NotBlank @Size(max = 160) String school,
            @Size(max = 120) String major,
            @Size(max = 80) String degree,
            LocalDate startDate,
            LocalDate endDate) {}
}
