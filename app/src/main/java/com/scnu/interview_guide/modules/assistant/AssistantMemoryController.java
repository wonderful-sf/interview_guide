package com.scnu.interview_guide.modules.assistant;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMemoryDTO;
import com.scnu.interview_guide.modules.assistant.service.AssistantMemoryService;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/assistant/memories")
@RequiredArgsConstructor
public class AssistantMemoryController {
    private final AssistantMemoryService service;

    @GetMapping
    public Result<AssistantMemoryDTO> list(@AuthenticationPrincipal AccountPrincipal account) {
        return Result.success(service.list(account.id(), account.role()));
    }

    @DeleteMapping("/{key}")
    public Result<Void> delete(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String key) {
        service.delete(account.id(), account.role(), key);
        return Result.success();
    }
}
