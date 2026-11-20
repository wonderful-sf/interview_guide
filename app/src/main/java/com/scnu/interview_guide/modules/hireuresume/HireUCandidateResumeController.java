package com.scnu.interview_guide.modules.hireuresume;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.infrastructure.export.PdfExportService;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeRequest;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/candidate/resume")
@RequiredArgsConstructor
public class HireUCandidateResumeController {
    private final OnlineResumeService resumes;
    private final PdfExportService pdf;

    @GetMapping
    public Result<OnlineResumeView> get(@AuthenticationPrincipal AccountPrincipal principal) {
        return Result.success(resumes.getMine(principal));
    }

    @PutMapping
    public Result<OnlineResumeView> save(@AuthenticationPrincipal AccountPrincipal principal,
                                         @Valid @RequestBody OnlineResumeRequest request) {
        return Result.success(resumes.save(principal, request));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal AccountPrincipal principal) {
        OnlineResumeView resume = resumes.getMine(principal);
        return pdfResponse(pdf.exportOnlineResume(resume));
    }

    static ResponseEntity<byte[]> pdfResponse(byte[] bytes) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("HireU在线简历.pdf", StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_PDF)
                .body(bytes);
    }
}
