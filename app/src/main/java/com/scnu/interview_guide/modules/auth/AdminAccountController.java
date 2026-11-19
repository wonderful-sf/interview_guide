package com.scnu.interview_guide.modules.auth;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.auth.dto.AdminAccountView;
import com.scnu.interview_guide.modules.auth.dto.CreateAdminRequest;
import com.scnu.interview_guide.modules.auth.dto.EnabledRequest;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.modules.auth.service.AdminAccountService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/accounts")
@RequiredArgsConstructor
public class AdminAccountController {
    private final AdminAccountService accounts;

    @GetMapping
    public Result<List<AdminAccountView>> list(@AuthenticationPrincipal AccountPrincipal actor) {
        return Result.success(accounts.listAccounts(actor));
    }

    @PostMapping
    public Result<AdminAccountView> create(@AuthenticationPrincipal AccountPrincipal actor,
                                           @Valid @RequestBody CreateAdminRequest request) {
        return Result.success(accounts.createAdmin(actor, request));
    }

    @PatchMapping("/{id}/enabled")
    public Result<AdminAccountView> setEnabled(@AuthenticationPrincipal AccountPrincipal actor,
                                               @PathVariable Long id,
                                               @Valid @RequestBody EnabledRequest request) {
        return Result.success(accounts.setEnabled(actor, id, request.enabled()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal AccountPrincipal actor, @PathVariable Long id) {
        accounts.deleteAccount(actor, id);
        return Result.success();
    }
}
