package com.scnu.interview_guide.modules.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.modules.auth.AccountPolicy;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.auth.dto.AccountView;
import com.scnu.interview_guide.modules.auth.dto.AuthCredentials;
import com.scnu.interview_guide.modules.auth.dto.CreateAdminRequest;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class AccountService {
    private final AccountMapper mapper;
    private final PasswordEncoder passwords;
    private final String unknownAccountHash;

    public AccountService(AccountMapper mapper, PasswordEncoder passwords) {
        this.mapper = mapper;
        this.passwords = passwords;
        this.unknownAccountHash = passwords.encode(UUID.randomUUID().toString());
    }

    /** 开放注册只允许 HR 和求职者。 */
    public void register(AuthCredentials input) {
        if (input.role() != AccountRole.HR && input.role() != AccountRole.CANDIDATE) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "平台管理员不开放注册");
        }
        AccountPolicy.validateUsername(input.username());
        AccountPolicy.validateNewPassword(input.password());
        try {
            insert(input.username(), input.password(), input.role());
        } catch (DuplicateKeyException e) {
            throw new BusinessException("该账号已被使用");
        }
    }

    /** 校验账号、密码和登录入口；角色始终取数据库中的值。 */
    public AccountPrincipal authenticate(AuthCredentials input) {
        AccountEntity account = find(input.username());
        String hash = account == null ? unknownAccountHash : account.getPasswordHash();
        boolean matches = utf8Bytes(input.password()) <= 72 && passwords.matches(input.password(), hash);
        if (!matches || account == null || !account.isEnabled() || account.getRole() != input.role()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号、密码或登录身份不正确");
        }
        return principal(account);
    }

    /** 首次启动按显式配置创建管理员，不改已有密码，也不把普通账号提升为管理员。 */
    public void bootstrapAdmin(String username, String password) {
        try {
            AccountPolicy.validateUsername(username);
            AccountPolicy.validateNewPassword(password);
        } catch (BusinessException error) {
            throw new IllegalStateException("管理员初始化配置无效: " + error.getMessage());
        }
        String normalized = AccountPolicy.normalizeUsername(username);
        AccountEntity existing = mapper.selectOne(Wrappers.<AccountEntity>lambdaQuery()
                .eq(AccountEntity::getUsername, normalized));
        if (existing != null) {
            if (existing.getRole() != AccountRole.ADMIN) {
                throw new IllegalStateException("管理员初始化账号已被普通账号使用，请另选账号");
            }
            return;
        }
        insert(normalized, password, AccountRole.ADMIN);
    }

    /** 管理员创建其他管理员账号；新账号默认启用且不开放公开注册。 */
    public AccountEntity createAdmin(CreateAdminRequest input) {
        AccountPolicy.validateUsername(input.username());
        AccountPolicy.validateNewPassword(input.password());
        try {
            return insert(input.username(), input.password(), AccountRole.ADMIN);
        } catch (DuplicateKeyException error) {
            throw new BusinessException("该账号已被使用");
        }
    }

    /** 查询安全的当前账号信息，不返回密码哈希或对象存储键。 */
    public AccountView getAccountView(Long id) {
        AccountEntity account = mapper.selectById(id);
        if (account == null || !account.isEnabled()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号不可用，请重新登录");
        }
        String avatarUrl = account.getAvatarKey() == null ? null
                : "/api/profile/avatar?v=" + account.getAvatarVersion();
        return new AccountView(account.getId(), account.getUsername(), account.getNickname(),
                account.getRole(), avatarUrl);
    }

    private AccountEntity find(String username) {
        return mapper.selectOne(Wrappers.<AccountEntity>lambdaQuery()
                .eq(AccountEntity::getUsername, AccountPolicy.normalizeUsername(username)));
    }

    private AccountEntity insert(String username, String password, AccountRole role) {
        AccountEntity account = new AccountEntity();
        String normalized = AccountPolicy.normalizeUsername(username);
        account.setUsername(normalized);
        account.setPasswordHash(passwords.encode(password));
        account.setRole(role);
        account.setNickname("用户" + normalized);
        account.setAvatarVersion(0L);
        account.setEnabled(true);
        account.setSessionVersion(0L);
        LocalDateTime now = LocalDateTime.now();
        account.setCreatedAt(now);
        account.setUpdatedAt(now);
        mapper.insert(account);
        return account;
    }

    private AccountPrincipal principal(AccountEntity account) {
        return new AccountPrincipal(account.getId(), account.getRole(), account.getSessionVersion());
    }

    private static int utf8Bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

}
