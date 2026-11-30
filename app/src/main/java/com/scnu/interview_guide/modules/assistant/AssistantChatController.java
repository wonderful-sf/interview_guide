package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.assistant.dto.AssistantChatDTO.*;
import com.scnu.interview_guide.modules.assistant.service.AssistantChatService;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/assistant/sessions")
@RequiredArgsConstructor
public class AssistantChatController {
    private final AssistantChatService service;

    @GetMapping
    public Result<List<Session>> list(@AuthenticationPrincipal AccountPrincipal account) {
        return Result.success(service.list(account.id()));
    }

    @PostMapping
    public Result<Session> create(@AuthenticationPrincipal AccountPrincipal account) {
        return Result.success(service.create(account.id()));
    }

    @GetMapping("/{id}")
    public Result<Detail> detail(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        return Result.success(service.detail(account.id(), id));
    }

    @PutMapping("/{id}/title")
    public Result<Session> rename(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id,
                                  @Valid @RequestBody RenameRequest input) {
        return Result.success(service.rename(account.id(), id, input.title()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        service.delete(account.id(), id);
        return Result.success();
    }

    @PostMapping("/{id}/messages")
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 30, interval = 1, timeUnit = TimeUnit.MINUTES)
    public Result<Reply> send(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id,
                               @Valid @RequestBody SendRequest input) {
        return Result.success(service.send(account, id, input));
    }
}
