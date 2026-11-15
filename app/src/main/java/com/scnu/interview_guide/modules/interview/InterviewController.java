package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController
@RequestMapping("/api/interview/sessions")
@RequiredArgsConstructor
public class InterviewController {
    private final InterviewSessionService sessions;
    private final InterviewHistoryService history;
    @GetMapping public Result<List<SessionListItemDTO>> list() { return Result.success(history.list()); }
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 5)
    @RateLimit(dimension = RateLimit.Dimension.IP, count = 5)
    @PostMapping public Result<InterviewSessionDTO> create(@Valid @RequestBody CreateInterviewRequest request) {
        return Result.success(sessions.createSession(request));
    }
    @GetMapping("/{id}") public Result<InterviewSessionDTO> get(@PathVariable String id) { return Result.success(sessions.getSession(id)); }
    @GetMapping("/unfinished/{resumeId}") public Result<InterviewSessionDTO> unfinished(@PathVariable Long resumeId) {
        return Result.success(sessions.unfinished(resumeId));
    }
    @GetMapping("/{id}/question") public Result<Map<String,Object>> question(@PathVariable String id) {
        return Result.success(sessions.currentQuestion(id));
    }
    @RateLimit(dimension = RateLimit.Dimension.GLOBAL, count = 10)
    @PostMapping("/{id}/answers") public Result<SubmitAnswerResponse> submit(@PathVariable String id, @Valid @RequestBody AnswerRequest request) {
        return Result.success(sessions.submit(id, request));
    }
    @PutMapping("/{id}/answers") public Result<Void> draft(@PathVariable String id, @Valid @RequestBody AnswerRequest request) {
        sessions.saveAnswer(id, request); return Result.success();
    }
    @PostMapping("/{id}/complete") public Result<Void> complete(@PathVariable String id) { sessions.complete(id); return Result.success(); }
    @GetMapping("/{id}/report") public Result<InterviewReportDTO> report(@PathVariable String id) { return Result.success(sessions.report(id)); }
    @GetMapping("/{id}/details") public Result<InterviewDetailDTO> detail(@PathVariable String id) { return Result.success(history.detail(id)); }
    @GetMapping("/{id}/export") public ResponseEntity<byte[]> export(@PathVariable String id) {
        byte[] bytes = history.export(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("模拟面试报告_" + id + ".pdf", StandardCharsets.UTF_8).build().toString()).body(bytes);
    }
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable String id) { history.delete(id); return Result.success(); }
}
