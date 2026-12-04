package com.scnu.interview_guide.modules.hireuresume.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender;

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
        LocalDateTime updatedAt,
        boolean communicated,
        List<Long> communicatedJobIds) {

    /**
     * 兼容求职者本人、聊天展示与历史快照：历史 resume_snapshot_json 没有沟通字段，
     * 反序列化必须走这个构造，否则缺失的 boolean 会直接报错。
     */
    @JsonCreator
    public OnlineResumeView(Long id, Long candidateAccountId, String nickname, String avatarUrl,
                            String fullName, ResumeGender gender, Integer age,
                            List<String> jobIntentions, List<String> skillTags,
                            List<OnlineResumeRequest.WorkExperience> workExperiences,
                            List<OnlineResumeRequest.ProjectExperience> projectExperiences,
                            List<OnlineResumeRequest.EducationExperience> educationExperiences,
                            boolean isPublic, LocalDateTime updatedAt) {
        this(id, candidateAccountId, nickname, avatarUrl, fullName, gender, age, jobIntentions, skillTags,
                workExperiences, projectExperiences, educationExperiences, isPublic, updatedAt,
                false, List.of());
    }

    /** 按当前 HR 与该求职者的沟通记录补齐已沟通标记。 */
    public OnlineResumeView withCommunicatedJobIds(List<Long> jobIds) {
        List<Long> ids = jobIds == null ? List.of() : jobIds;
        return new OnlineResumeView(id, candidateAccountId, nickname, avatarUrl, fullName, gender, age,
                jobIntentions, skillTags, workExperiences, projectExperiences, educationExperiences,
                isPublic, updatedAt, !ids.isEmpty(), ids);
    }
}
