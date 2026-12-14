package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.assistant.dto.AssistantCandidateSummary;
import com.scnu.interview_guide.modules.assistant.dto.AssistantJobSummary;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewRequest;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewResult;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext;
import com.scnu.interview_guide.modules.assistant.dto.CandidateInterviewReviewSummary;
import com.scnu.interview_guide.modules.assistant.dto.CandidateResumeAnalysisSummary;
import com.scnu.interview_guide.modules.assistant.dto.HrConversationRequest;
import com.scnu.interview_guide.modules.assistant.service.HrAssistantToolService;
import com.scnu.interview_guide.modules.assistant.service.InternalAssistantToolService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService.StartedConversation;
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
import java.util.Map;

@RestController
@RequestMapping("/internal/v1/assistant-tools")
@RequiredArgsConstructor
public class InternalAssistantToolController {
    private final HireUJobService jobs;
    private final InternalAssistantToolService tools;
    private final HrAssistantToolService hrTools;
    private final HireUConversationService conversations;

    @GetMapping("/jobs")
    public Result<List<AssistantJobSummary>> searchJobs(@RequestParam(required = false) String q,
                                                       @RequestParam(required = false) String skillTag,
                                                       @RequestParam(required = false) String city,
                                                       @RequestParam(required = false) EmploymentType employmentType,
                                                       @RequestParam(defaultValue = "10") int limit,
                                                       @RequestParam(required = false) Long candidateAccountId,
                                                       @RequestParam(defaultValue = "false") boolean excludeCommunicated) {
        List<JobView> matched = jobs.searchPublished(q, skillTag, city, employmentType,
                Math.clamp(limit, 1, 20), candidateAccountId, excludeCommunicated);
        Map<Long, Long> existing = candidateAccountId == null ? Map.of()
                : conversations.findConversationIdsByJob(candidateAccountId,
                matched.stream().map(JobView::id).toList());
        return Result.success(matched.stream()
                .map(job -> AssistantJobSummary.from(job, existing.get(job.id()))).toList());
    }

    @GetMapping("/jobs/{jobId}")
    public Result<JobView> jobDetail(@PathVariable Long jobId) {
        return Result.success(jobs.getPublished(jobId));
    }

    @GetMapping("/candidates/{accountId}/profile-context")
    public Result<CandidateProfileContext> profileContext(@PathVariable Long accountId) {
        return Result.success(tools.profileContext(accountId));
    }

    @GetMapping("/candidates/{accountId}/resume-analyses")
    public Result<List<CandidateResumeAnalysisSummary>> resumeAnalyses(
            @PathVariable Long accountId, @RequestParam(defaultValue = "3") int limit) {
        return Result.success(tools.resumeAnalyses(accountId, limit));
    }

    @GetMapping("/candidates/{accountId}/interview-reviews")
    public Result<List<CandidateInterviewReviewSummary>> interviewReviews(
            @PathVariable Long accountId, @RequestParam(defaultValue = "5") int limit) {
        return Result.success(tools.interviewReviews(accountId, limit));
    }

    @PostMapping("/mock-interviews")
    public Result<AssistantMockInterviewResult> createMockInterview(@Valid @RequestBody AssistantMockInterviewRequest request) {
        return Result.success(tools.createMockInterview(request));
    }

    @GetMapping("/hr/{hrAccountId}/context")
    public Result<List<AssistantJobSummary>> hrContext(@PathVariable Long hrAccountId) {
        return Result.success(hrTools.context(hrAccountId));
    }

    @GetMapping("/hr/{hrAccountId}/candidates")
    public Result<List<AssistantCandidateSummary>> hrCandidates(@PathVariable Long hrAccountId,
                                                                @RequestParam(required = false) String q,
                                                                @RequestParam(required = false) List<String> skillTags,
                                                                @RequestParam(required = false) Long jobId,
                                                                @RequestParam(defaultValue = "false") boolean excludeCommunicated,
                                                                @RequestParam(defaultValue = "10") int limit) {
        return Result.success(hrTools.searchCandidates(hrAccountId, q, skillTags, jobId,
                excludeCommunicated, limit));
    }

    @GetMapping("/hr/{hrAccountId}/candidates/{candidateId}")
    public Result<AssistantCandidateSummary> hrCandidate(@PathVariable Long hrAccountId,
                                                         @PathVariable Long candidateId,
                                                         @RequestParam(required = false) Long jobId) {
        return Result.success(hrTools.candidate(hrAccountId, candidateId, jobId));
    }

    @PostMapping("/hr/conversations")
    public Result<StartedConversation> startHrConversation(@Valid @RequestBody HrConversationRequest request) {
        return Result.success(conversations.startForHr(request.hrAccountId(), request.candidateId(),
                request.jobId(), request.greeting()));
    }
}
