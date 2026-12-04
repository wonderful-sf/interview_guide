package com.scnu.interview_guide.modules.hireuresume;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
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
import java.util.Map;

@RestController
@RequestMapping("/api/hr/resumes")
@RequiredArgsConstructor
public class HrResumeController {
    private final OnlineResumeService resumes;
    private final HireUConversationService conversations;

    @GetMapping
    public Result<List<OnlineResumeView>> search(@RequestParam(required = false) String q,
                                                 @RequestParam(required = false) String tag,
                                                 @AuthenticationPrincipal AccountPrincipal hr) {
        return Result.success(withConversations(hr, resumes.searchForHr(q, tag)));
    }

    @GetMapping("/{candidateId}")
    public Result<OnlineResumeView> detail(@PathVariable Long candidateId,
                                           @AuthenticationPrincipal AccountPrincipal hr) {
        return Result.success(withConversations(hr, List.of(resumes.getPublicForHr(candidateId))).get(0));
    }

    /** 只按当前 HR 自己的会话补齐已沟通标记，不返回其他 HR 的记录。 */
    private List<OnlineResumeView> withConversations(AccountPrincipal hr, List<OnlineResumeView> views) {
        if (views.isEmpty()) return views;
        Map<Long, Map<Long, HireUConversationService.ConversationBrief>> existing =
                conversations.findByHrAndCandidates(hr.id(),
                        views.stream().map(OnlineResumeView::candidateAccountId).toList());
        return views.stream()
                .map(view -> view.withCommunicatedJobIds(existing.containsKey(view.candidateAccountId())
                        ? List.copyOf(existing.get(view.candidateAccountId()).keySet()) : List.of()))
                .toList();
    }
}
