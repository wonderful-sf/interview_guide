package com.scnu.interview_guide.modules.hireujob;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
@RequiredArgsConstructor
public class HireUJobController {
    private final HireUJobService jobs;
    private final HireUConversationService conversations;

    @GetMapping
    public Result<List<JobView>> search(@RequestParam(required = false) String q,
                                        @RequestParam(required = false) String tag,
                                        @RequestParam(required = false) String category,
                                        @AuthenticationPrincipal AccountPrincipal candidate) {
        return Result.success(withConversations(candidate, jobs.searchPublished(q, tag == null ? category : tag)));
    }

    @GetMapping({"/tags", "/categories"})
    public Result<List<String>> tags() {
        return Result.success(jobs.listPublishedSkillTags());
    }

    @GetMapping("/{id}")
    public Result<JobView> detail(@PathVariable Long id, @AuthenticationPrincipal AccountPrincipal candidate) {
        return Result.success(withConversations(candidate, List.of(jobs.getPublished(id))).get(0));
    }

    /** 只按当前求职者自己的会话补齐已沟通标记。 */
    private List<JobView> withConversations(AccountPrincipal candidate, List<JobView> views) {
        if (views.isEmpty()) return views;
        Map<Long, Long> existing = conversations.findConversationIdsByJob(candidate.id(),
                views.stream().map(JobView::id).toList());
        return views.stream().map(job -> job.withConversation(existing.get(job.id()))).toList();
    }
}
