package com.scnu.interview_guide.modules.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.dto.AuthDTO;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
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
    public void register(AuthDTO.Credentials input) {
        if (input.role() != AccountRole.HR && input.role() != AccountRole.CANDIDATE) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "平台管理员不开放注册");
        }
        checkNewPassword(input.password());
        try {
            insert(normalize(input.username()), input.password(), input.role());
        } catch (DuplicateKeyException e) {
            throw new BusinessException("该账号已被使用");
        }
    }

    /** 校验账号、密码和登录入口；角色始终取数据库中的值。 */
    public AuthDTO.Account authenticate(AuthDTO.Credentials input) {
        AccountEntity account = find(normalize(input.username()));
        String hash = account == null ? unknownAccountHash : account.getPasswordHash();
        boolean matches = utf8Bytes(input.password()) <= 72 && passwords.matches(input.password(), hash);
        if (!matches || account == null || account.getRole() != input.role()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号、密码或登录身份不正确");
        }
        return new AuthDTO.Account(account.getId(), account.getUsername(), account.getRole());
    }

    /** 首次启动按显式配置创建管理员，不改已有密码，也不把普通账号提升为管理员。 */
    public void bootstrapAdmin(String username, String password) {
        if (!username.matches(AuthDTO.USERNAME_PATTERN)) {
            throw new IllegalStateException("管理员初始化账号须为 3–32 位字母、数字或下划线");
        }
        String normalized = normalize(username);
        AccountEntity existing = find(normalized);
        if (existing != null) {
            if (existing.getRole() != AccountRole.ADMIN) {
                throw new IllegalStateException("管理员初始化账号已被普通账号使用，请另选账号");
            }
            return;
        }
        // 配置错误只暴露校验原因，不记录凭据。
        checkNewPassword(password);
        insert(normalized, password, AccountRole.ADMIN);
    }

    private AccountEntity find(String username) {
        return mapper.selectOne(Wrappers.<AccountEntity>lambdaQuery().eq(AccountEntity::getUsername, username));
    }

    private void insert(String username, String password, AccountRole role) {
        AccountEntity account = new AccountEntity();
        account.setUsername(username);
        account.setPasswordHash(passwords.encode(password));
        account.setRole(role);
        mapper.insert(account);
    }

    private static void checkNewPassword(String password) {
        if (password.isBlank() || password.length() < 6 || utf8Bytes(password) > 72) {
            throw new BusinessException("密码至少 6 位，且 UTF-8 编码不超过 72 字节");
        }
    }

    private static int utf8Bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String normalize(String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
