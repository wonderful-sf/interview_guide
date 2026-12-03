package com.scnu.interview_guide.modules.assistant.dto;

import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest.EducationExperience;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest.ProjectExperience;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest.WorkExperience;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.resume.dto.ResumeFileDTO;

import java.util.List;

public record CandidateProfileContext(OnlineResume onlineResume, ResumeFileDTO latestUploadedResume,
                                      List<PresetSkill> presetSkills, List<Long> completedKbIds) {

    /** 助手只读取出题和求职所需的字段。 */
    public record OnlineResume(List<String> jobIntentions, List<String> skillTags,
                               List<WorkExperience> workExperiences, List<ProjectExperience> projectExperiences,
                               List<EducationExperience> educationExperiences) {
        public static OnlineResume from(OnlineResumeView view) {
            return new OnlineResume(view.jobIntentions(), view.skillTags(),
                    view.workExperiences(), view.projectExperiences(), view.educationExperiences());
        }
    }

    public record PresetSkill(String id, String name, String description) {}
}
