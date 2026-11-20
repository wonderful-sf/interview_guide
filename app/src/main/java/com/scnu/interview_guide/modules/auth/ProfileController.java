package com.scnu.interview_guide.modules.auth;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.dto.PasswordChangeRequest;
import com.scnu.interview_guide.modules.auth.dto.ProfileUpdateRequest;
import com.scnu.interview_guide.modules.auth.dto.ProfileView;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.ProfileService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/profile")
@RequiredArgsConstructor
public class ProfileController {
    private final ProfileService profiles;
    private final HttpSessionSecurityContextRepository sessions;

    @GetMapping
    public Result<ProfileView> get(@AuthenticationPrincipal AccountPrincipal principal) {
        return Result.success(profiles.getProfile(principal));
    }

    @PutMapping
    public Result<ProfileView> update(@AuthenticationPrincipal AccountPrincipal principal,
                                      @Valid @RequestBody ProfileUpdateRequest request) {
        return Result.success(profiles.updateProfile(principal, request));
    }

    @PostMapping("/password")
    public Result<Void> changePassword(@AuthenticationPrincipal AccountPrincipal principal,
                                       @Valid @RequestBody PasswordChangeRequest request,
                                       HttpServletRequest servletRequest, HttpServletResponse response) {
        profiles.changePassword(principal, request);
        var logout = new SecurityContextLogoutHandler();
        logout.setSecurityContextRepository(sessions);
        logout.logout(servletRequest, response, org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication());
        return Result.success();
    }

    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<ProfileView> uploadAvatar(@AuthenticationPrincipal AccountPrincipal principal,
                                            @RequestParam("file") MultipartFile file) {
        return Result.success(profiles.updateAvatar(principal, file));
    }

    @DeleteMapping("/avatar")
    public Result<ProfileView> deleteAvatar(@AuthenticationPrincipal AccountPrincipal principal) {
        return Result.success(profiles.deleteAvatar(principal));
    }

    @GetMapping("/avatar")
    public ResponseEntity<byte[]> avatar(@AuthenticationPrincipal AccountPrincipal principal) {
        var avatar = profiles.downloadAvatar(principal);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(avatar.contentType()))
                .body(avatar.bytes());
    }
}
