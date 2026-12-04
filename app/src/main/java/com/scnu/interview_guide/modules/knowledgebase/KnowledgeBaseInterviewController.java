package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.interview.dto.InterviewSessionDTO;
import com.scnu.interview_guide.modules.knowledgebase.dto.KnowledgeBaseInterviewDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseInterviewService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** 容量和创建入口；答题、评估及报告继续走已有文字面试接口。 */
@RestController
@RequiredArgsConstructor
public class KnowledgeBaseInterviewController {
    private final KnowledgeBaseInterviewService service;

    @GetMapping("/api/knowledgebase/{id}/interview-capacity")
    public Result<Capacity> capacity(@PathVariable Long id, @RequestParam(required=false) String category,
            @RequestParam(defaultValue="mid") String difficulty, @RequestParam(defaultValue="5") int mainQuestionCount) {
        return Result.success(service.getCapacity(id,category,difficulty,mainQuestionCount));
    }

    /** 创建知识库面试；登录求职者的账号必须写入会话，避免产生无主会话。 */
    @PostMapping("/api/knowledgebase-interviews/sessions")
    public Result<InterviewSessionDTO> create(@AuthenticationPrincipal AccountPrincipal account,
            @Valid @RequestBody CreateRequest request) {
        return Result.success(service.createSession(request, account != null ? account.id() : null));
    }
}
