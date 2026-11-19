package com.scnu.interview_guide.modules.hireujob;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireujob.dto.JobRequest;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/jobs")
@RequiredArgsConstructor
public class HireUJobController {
    private final HireUJobService jobs;

    @GetMapping
    public Result<List<JobView>> search(@AuthenticationPrincipal AccountPrincipal principal,
                                        @RequestParam(required = false) String q,
                                        @RequestParam(required = false) String tag,
                                        @RequestParam(required = false) String category) {
        return Result.success(jobs.searchPublished(principal, q, tag == null ? category : tag));
    }

    @GetMapping({"/tags", "/categories"})
    public Result<List<String>> tags(@AuthenticationPrincipal AccountPrincipal principal) {
        return Result.success(jobs.listPublishedSkillTags(principal));
    }

    @GetMapping("/{id}")
    public Result<JobView> detail(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable Long id) {
        return Result.success(jobs.getPublished(principal, id));
    }
}
