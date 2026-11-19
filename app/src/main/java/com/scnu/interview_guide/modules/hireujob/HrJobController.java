package com.scnu.interview_guide.modules.hireujob;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireujob.dto.JobRequest;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.enums.JobStatus;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/hr/jobs")
@RequiredArgsConstructor
public class HrJobController {
    private final HireUJobService jobs;

    @GetMapping
    public Result<List<JobView>> mine(@AuthenticationPrincipal AccountPrincipal principal) {
        return Result.success(jobs.listMine(principal));
    }

    @PostMapping
    public Result<JobView> create(@AuthenticationPrincipal AccountPrincipal principal,
                                  @Valid @RequestBody JobRequest request) {
        return Result.success(jobs.create(principal, request));
    }

    @PutMapping("/{id}")
    public Result<JobView> update(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable Long id,
                                  @Valid @RequestBody JobRequest request) {
        return Result.success(jobs.update(principal, id, request));
    }

    @PatchMapping("/{id}/status")
    public Result<JobView> status(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable Long id,
                                  @RequestParam JobStatus status) {
        return Result.success(jobs.setStatus(principal, id, status));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable Long id) {
        jobs.delete(principal, id);
        return Result.success();
    }
}
