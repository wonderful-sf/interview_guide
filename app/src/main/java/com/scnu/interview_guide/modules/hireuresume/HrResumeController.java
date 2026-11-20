package com.scnu.interview_guide.modules.hireuresume;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/hr/resumes")
@RequiredArgsConstructor
public class HrResumeController {
    private final OnlineResumeService resumes;

    @GetMapping
    public Result<List<OnlineResumeView>> search(@AuthenticationPrincipal AccountPrincipal principal,
                                                 @RequestParam(required = false) String q,
                                                 @RequestParam(required = false) String tag) {
        return Result.success(resumes.searchForHr(principal, q, tag));
    }

    @GetMapping("/{candidateId}")
    public Result<OnlineResumeView> detail(@AuthenticationPrincipal AccountPrincipal principal,
                                           @PathVariable Long candidateId) {
        return Result.success(resumes.getPublicForHr(principal, candidateId));
    }
}
