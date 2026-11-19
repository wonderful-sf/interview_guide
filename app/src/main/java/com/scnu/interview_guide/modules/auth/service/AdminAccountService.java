package com.scnu.interview_guide.modules.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.auth.dto.AdminAccountView;
import com.scnu.interview_guide.modules.auth.dto.CreateAdminRequest;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAccountService {
    private final AccountMapper mapper;
    private final AccountService accounts;
    private final FileStorageService storage;

    /** 返回平台账号列表，不包含任何密码字段。 */
    public List<AdminAccountView> listAccounts(AccountPrincipal actor) {
        requireAdmin(actor);
        return mapper.selectList(Wrappers.<AccountEntity>lambdaQuery().orderByDesc(AccountEntity::getId))
                .stream().map(this::toView).toList();
    }

    /** 由当前管理员创建一个独立的平台管理员账号。 */
    @Transactional
    public AdminAccountView createAdmin(AccountPrincipal actor, CreateAdminRequest request) {
        requireAdmin(actor);
        return toView(accounts.createAdmin(request));
    }

    /** 启用或停用账号；当前管理员不能停用自己。 */
    @Transactional
    public AdminAccountView setEnabled(AccountPrincipal actor, Long accountId, boolean enabled) {
        requireAdmin(actor);
        if (!enabled && actor.id().equals(accountId)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不能停用当前管理员账号");
        }

        AccountEntity account = mapper.selectById(accountId);
        if (account == null) throw new BusinessException(ErrorCode.NOT_FOUND, "账号不存在");
        if (account.isEnabled() != enabled) {
            account.setEnabled(enabled);
            if (!enabled) account.setSessionVersion(account.getSessionVersion() + 1);
            account.setUpdatedAt(LocalDateTime.now());
            if (mapper.updateById(account) != 1) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新账号状态失败");
            }
        }
        return toView(account);
    }

    /** 删除其他平台账号及其所属岗位，提交后清理账号头像。 */
    @Transactional
    public void deleteAccount(AccountPrincipal actor, Long accountId) {
        requireAdmin(actor);
        if (actor.id().equals(accountId)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不能删除当前管理员账号");
        }

        AccountEntity account = mapper.selectOne(Wrappers.<AccountEntity>lambdaQuery()
                .eq(AccountEntity::getId, accountId).last("FOR UPDATE"));
        if (account == null) throw new BusinessException(ErrorCode.NOT_FOUND, "账号不存在");
        if (mapper.deleteById(accountId) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "删除账号失败");
        }

        String avatarKey = account.getAvatarKey();
        if (avatarKey != null) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        storage.deleteAvatar(avatarKey);
                    } catch (RuntimeException error) {
                        log.warn("账号已删除，头像文件清理失败，需按存储键补偿: id={}, key={}",
                                accountId, avatarKey, ErrorLogSanitizer.forLogging(error));
                    }
                }
            });
        }
    }

    private void requireAdmin(AccountPrincipal actor) {
        if (actor == null || actor.role() != AccountRole.ADMIN) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅平台管理员可以管理账号");
        }
    }

    private AdminAccountView toView(AccountEntity account) {
        return new AdminAccountView(account.getId(), account.getUsername(), account.getNickname(),
                account.getRole(), account.isEnabled(), account.getCreatedAt());
    }
}
