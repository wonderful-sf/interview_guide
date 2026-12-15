package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController
@RequestMapping("/api/interview/sessions")
@RequiredArgsConstructor
public class InterviewController {
    private final InterviewSessionService sessions;
    private final InterviewHistoryService history;
    private final InterviewPersistenceService persistence;
    private final AdaptiveInterviewService adaptive;

    @GetMapping
    public Result<List<SessionListItemDTO>> list(@AuthenticationPrincipal AccountPrincipal account) {
        return Result.success(history.list(account.id()));
    }

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 5)
    @PostMapping
    public Result<InterviewSessionDTO> create(@AuthenticationPrincipal AccountPrincipal account,
                                              @Valid @RequestBody CreateInterviewRequest request) {
        return Result.success(sessions.createSession(account.id(), request));
    }

    @PostMapping(value = "/adaptive", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 5)
    public Flux<ServerSentEvent<String>> createAdaptive(@AuthenticationPrincipal AccountPrincipal account,
            @Valid @RequestBody AdaptiveInterviewRequest request) {
        return adaptive.create(account.id(), request);
    }

    @PostMapping(value = "/{id}/adaptive/turns", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    public Flux<ServerSentEvent<String>> adaptiveTurn(@AuthenticationPrincipal AccountPrincipal account,
            @PathVariable String id, @Valid @RequestBody AdaptiveTurnRequest request) {
        return adaptive.submit(account.id(), id, request);
    }

    @PostMapping(value = "/{id}/adaptive/finish", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    public Flux<ServerSentEvent<String>> adaptiveFinish(@AuthenticationPrincipal AccountPrincipal account,
            @PathVariable String id, @Valid @RequestBody AdaptiveTurnRequest request) {
        return adaptive.finish(account.id(), id, request);
    }

    @GetMapping("/{id}/adaptive")
    public Result<Map<String,Object>> adaptiveDetail(@AuthenticationPrincipal AccountPrincipal account,
            @PathVariable String id) {
        return Result.success(adaptive.detail(account.id(), id));
    }

    @GetMapping("/{id}")
    public Result<InterviewSessionDTO> get(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        return Result.success(sessions.getSession(id));
    }

    @GetMapping("/unfinished/{resumeId}")
    public Result<InterviewSessionDTO> unfinished(@AuthenticationPrincipal AccountPrincipal account,
                                                  @PathVariable Long resumeId) {
        return Result.success(sessions.unfinished(account.id(), resumeId));
    }

    @GetMapping("/{id}/question")
    public Result<Map<String,Object>> question(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        return Result.success(sessions.currentQuestion(id));
    }

    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    @PostMapping("/{id}/answers")
    public Result<SubmitAnswerResponse> submit(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id,
                                                @Valid @RequestBody AnswerRequest request) {
        persistence.requireAccessible(id, account.id());
        return Result.success(sessions.submit(id, request));
    }

    @PutMapping("/{id}/answers")
    public Result<Void> draft(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id,
                              @Valid @RequestBody AnswerRequest request) {
        persistence.requireAccessible(id, account.id());
        sessions.saveAnswer(id, request);
        return Result.success();
    }

    @PostMapping("/{id}/complete")
    public Result<Void> complete(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        sessions.complete(id);
        return Result.success();
    }

    @GetMapping("/{id}/report")
    public Result<InterviewReportDTO> report(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        return Result.success(sessions.report(id));
    }

    @GetMapping("/{id}/details")
    public Result<InterviewDetailDTO> detail(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        return Result.success(history.detail(id));
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        byte[] bytes = history.export(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("模拟面试报告_" + id + ".pdf", StandardCharsets.UTF_8).build().toString()).body(bytes);
    }
    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal AccountPrincipal account, @PathVariable String id) {
        persistence.requireAccessible(id, account.id());
        history.delete(id, account.id());
        return Result.success();
    }
}
