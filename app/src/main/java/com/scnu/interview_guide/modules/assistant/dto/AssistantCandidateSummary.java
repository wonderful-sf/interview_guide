package com.scnu.interview_guide.modules.assistant.dto;

import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest;
import com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender;

import java.util.List;

/** HR 助手候选人摘要，只保留公开职业信息，不含手机号、微信号等联系方式。 */
public record AssistantCandidateSummary(
        Long candidateAccountId,
        String displayName,
        ResumeGender gender,
        Integer age,
        List<String> jobIntentions,
        List<String> skillTags,
        List<OnlineResumeRequest.WorkExperience> workExperiences,
        List<OnlineResumeRequest.ProjectExperience> projectExperiences,
        List<OnlineResumeRequest.EducationExperience> educationExperiences,
        boolean communicated,
        List<Long> communicatedJobIds,
        Long existingConversationId,
        String existingConversationStatus) {}
