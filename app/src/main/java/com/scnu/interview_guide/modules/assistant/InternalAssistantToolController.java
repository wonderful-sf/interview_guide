package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.assistant.dto.AssistantJobSummary;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewRequest;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewResult;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext;
import com.scnu.interview_guide.modules.assistant.service.InternalAssistantToolService;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/internal/v1/assistant-tools")
@RequiredArgsConstructor
public class InternalAssistantToolController {
    private final HireUJobService jobs;
    private final InternalAssistantToolService tools;

    @GetMapping("/jobs")
    public Result<List<AssistantJobSummary>> searchJobs(@RequestParam(required = false) String q,
                                                       @RequestParam(required = false) String skillTag,
                                                       @RequestParam(required = false) String city,
                                                       @RequestParam(required = false) EmploymentType employmentType,
                                                       @RequestParam(defaultValue = "10") int limit) {
        return Result.success(jobs.searchPublished(q, skillTag, city, employmentType, Math.clamp(limit, 1, 20)).stream()
                .map(AssistantJobSummary::from).toList());
    }

    @GetMapping("/jobs/{jobId}")
    public Result<JobView> jobDetail(@PathVariable Long jobId) {
        return Result.success(jobs.getPublished(jobId));
    }

    @GetMapping("/candidates/{accountId}/profile-context")
    public Result<CandidateProfileContext> profileContext(@PathVariable Long accountId) {
        return Result.success(tools.profileContext(accountId));
    }

    @PostMapping("/mock-interviews")
    public Result<AssistantMockInterviewResult> createMockInterview(@Valid @RequestBody AssistantMockInterviewRequest request) {
        return Result.success(tools.createMockInterview(request));
    }
}
