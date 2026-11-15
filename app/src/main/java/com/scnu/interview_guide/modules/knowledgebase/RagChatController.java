package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.knowledgebase.dto.RagChatDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.service.RagChatSessionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import java.util.List;

@RestController
@RequestMapping("/api/rag-chat/sessions")
@RequiredArgsConstructor
public class RagChatController {
    private final RagChatSessionService service;

    @PostMapping
    public Result<SessionDTO> create(@Valid @RequestBody CreateSessionRequest request) {
        return Result.success(service.createSession(request));
    }
    @GetMapping
    public Result<List<SessionListItemDTO>> list() { return Result.success(service.listSessions()); }
    @GetMapping("/{id}")
    public Result<SessionDetailDTO> detail(@PathVariable Long id) { return Result.success(service.getSessionDetail(id)); }
    @PutMapping("/{id}/title")
    public Result<Void> title(@PathVariable Long id, @Valid @RequestBody UpdateTitleRequest request) {
        service.updateSessionTitle(id, request.title()); return Result.success(null);
    }
    @PutMapping("/{id}/knowledge-bases")
    public Result<Void> knowledgeBases(@PathVariable Long id, @Valid @RequestBody UpdateKnowledgeBasesRequest request) {
        service.updateSessionKnowledgeBases(id, request.knowledgeBaseIds()); return Result.success(null);
    }
    @PutMapping("/{id}/pin")
    public Result<Void> pin(@PathVariable Long id) { service.togglePin(id); return Result.success(null); }
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) { service.deleteSession(id); return Result.success(null); }

    @PostMapping("/{id}/messages/cancel")
    public Result<Void> cancel(@PathVariable Long id) { service.cancelMessage(id); return Result.success(null); }

    @PostMapping(value="/{id}/messages/stream", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> send(@PathVariable Long id, @Valid @RequestBody SendMessageRequest request) {
        return service.sendMessageStream(id, request.question()).map(RagStreamEvents::data)
                .onErrorResume(error -> Flux.just(RagStreamEvents.error(error)));
    }
}
