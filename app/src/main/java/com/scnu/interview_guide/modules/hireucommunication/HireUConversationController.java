package com.scnu.interview_guide.modules.hireucommunication;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.service.ProfileService;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConsentRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationListItem;
import com.scnu.interview_guide.modules.hireucommunication.dto.ConversationView;
import com.scnu.interview_guide.modules.hireucommunication.dto.RespondResumeRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.SendMessageRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.ShareResumeRequest;
import com.scnu.interview_guide.modules.hireucommunication.dto.StartForHrRequest;
import com.scnu.interview_guide.modules.hireucommunication.service.HireUConversationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/hireu/conversations")
@RequiredArgsConstructor
public class HireUConversationController {
    private final HireUConversationService conversations;
    private final ProfileService profiles;

    @GetMapping
    public Result<List<ConversationListItem>> list(@AuthenticationPrincipal AccountPrincipal principal) {
        return Result.success(conversations.list(principal));
    }

    @PostMapping("/from-job/{jobId}")
    public Result<ConversationView> startFromJob(@AuthenticationPrincipal AccountPrincipal principal,
                                                 @PathVariable Long jobId) {
        Long id = conversations.startForCandidate(principal, jobId);
        return Result.success(conversations.get(principal, id, null));
    }

    @PostMapping("/from-resume/{candidateId}")
    public Result<ConversationView> startFromResume(@AuthenticationPrincipal AccountPrincipal principal,
                                                    @PathVariable Long candidateId,
                                                    @Valid @RequestBody StartForHrRequest request) {
        Long id = conversations.startForHr(principal, candidateId, request.jobId());
        return Result.success(conversations.get(principal, id, null));
    }

    @GetMapping("/{id}")
    public Result<ConversationView> get(@AuthenticationPrincipal AccountPrincipal principal,
                                        @PathVariable Long id,
                                        @RequestParam(required = false) Long afterMessageId) {
        return Result.success(conversations.get(principal, id, afterMessageId));
    }

    @GetMapping("/{id}/avatar")
    public ResponseEntity<byte[]> counterpartAvatar(@AuthenticationPrincipal AccountPrincipal principal,
                                                    @PathVariable Long id) {
        Long counterpartId = conversations.counterpartAvatarAccountId(principal, id);
        var avatar = profiles.downloadAvatarForAccount(counterpartId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(avatar.contentType()))
                .body(avatar.bytes());
    }

    @PostMapping("/{id}/messages")
    public Result<ConversationView> send(@AuthenticationPrincipal AccountPrincipal principal,
                                         @PathVariable Long id,
                                         @Valid @RequestBody SendMessageRequest request) {
        return Result.success(conversations.sendMessage(principal, id, request.content()));
    }

    @PostMapping("/{id}/contacts/request")
    public Result<ConversationView> requestContacts(@AuthenticationPrincipal AccountPrincipal principal,
                                                    @PathVariable Long id) {
        return Result.success(conversations.requestContacts(principal, id));
    }

    @PostMapping("/{id}/contacts/respond")
    public Result<ConversationView> respondContacts(@AuthenticationPrincipal AccountPrincipal principal,
                                                    @PathVariable Long id,
                                                    @RequestBody ConsentRequest request) {
        return Result.success(conversations.respondContacts(principal, id, request));
    }

    @PostMapping("/{id}/resume/request")
    public Result<ConversationView> requestResume(@AuthenticationPrincipal AccountPrincipal principal,
                                                  @PathVariable Long id) {
        return Result.success(conversations.requestResume(principal, id));
    }

    @PostMapping("/{id}/resume/respond")
    public Result<ConversationView> respondResume(@AuthenticationPrincipal AccountPrincipal principal,
                                                  @PathVariable Long id,
                                                  @Valid @RequestBody RespondResumeRequest request) {
        return Result.success(conversations.respondResume(principal, id, request));
    }

    @PostMapping("/{id}/resume/send")
    public Result<ConversationView> shareResume(@AuthenticationPrincipal AccountPrincipal principal,
                                                @PathVariable Long id,
                                                @Valid @RequestBody ShareResumeRequest request) {
        return Result.success(conversations.shareResume(principal, id, request.resumeId()));
    }

    @GetMapping({"/{id}/resume/file", "/{id}/resume.pdf"})
    public ResponseEntity<byte[]> downloadResume(@AuthenticationPrincipal AccountPrincipal principal,
                                                 @PathVariable Long id) {
        var resume = conversations.downloadSharedResume(principal, id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(resume.filename(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(resume.legacyPdf() ? MediaType.APPLICATION_PDF : MediaType.APPLICATION_OCTET_STREAM)
                .body(resume.contents());
    }

    @PostMapping("/{id}/not-interested")
    public Result<ConversationView> markNotInterested(@AuthenticationPrincipal AccountPrincipal principal,
                                                       @PathVariable Long id) {
        return Result.success(conversations.markNotInterested(principal, id));
    }

    @PostMapping("/{id}/confirm-close")
    public Result<ConversationView> confirmClose(@AuthenticationPrincipal AccountPrincipal principal,
                                                  @PathVariable Long id) {
        return Result.success(conversations.confirmClose(principal, id));
    }
}
