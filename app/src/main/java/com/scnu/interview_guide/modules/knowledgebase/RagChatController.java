package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.knowledgebase.dto.RagChatDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.service.RagChatSessionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import java.util.List;

@RestController
@RequestMapping("/api/rag-chat/sessions")
@RequiredArgsConstructor
public class RagChatController {
    private final RagChatSessionService service;

    @PostMapping
    public Result<SessionDTO> create(@AuthenticationPrincipal AccountPrincipal account,
                                     @Valid @RequestBody CreateSessionRequest request) {
        return Result.success(service.createSession(account.id(), request));
    }

    @GetMapping
    public Result<List<SessionListItemDTO>> list(@AuthenticationPrincipal AccountPrincipal account) {
        return Result.success(service.listSessions(account.id()));
    }

    @GetMapping("/{id}")
    public Result<SessionDetailDTO> detail(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        return Result.success(service.getSessionDetail(account.id(), id));
    }

    @PutMapping("/{id}/title")
    public Result<Void> title(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id,
                              @Valid @RequestBody UpdateTitleRequest request) {
        service.updateSessionTitle(account.id(), id, request.title());
        return Result.success();
    }

    @PutMapping("/{id}/knowledge-bases")
    public Result<Void> knowledgeBases(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id,
                                       @Valid @RequestBody UpdateKnowledgeBasesRequest request) {
        service.updateSessionKnowledgeBases(account.id(), id, request.knowledgeBaseIds());
        return Result.success();
    }

    @PutMapping("/{id}/pin")
    public Result<Void> pin(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        service.togglePin(account.id(), id);
        return Result.success();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        service.deleteSession(account.id(), id);
        return Result.success();
    }

    @PostMapping("/{id}/messages/cancel")
    public Result<Void> cancel(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id) {
        service.cancelMessage(account.id(), id);
        return Result.success();
    }

    @PostMapping(value="/{id}/messages/stream", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> send(@AuthenticationPrincipal AccountPrincipal account, @PathVariable Long id,
                                             @Valid @RequestBody SendMessageRequest request) {
        return service.sendMessageStream(account.id(), id, request.question()).map(RagStreamEvents::data)
                .onErrorResume(error -> Flux.just(RagStreamEvents.error(error)));
    }
}
