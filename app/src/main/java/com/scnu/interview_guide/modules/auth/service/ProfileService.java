package com.scnu.interview_guide.modules.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.modules.auth.AccountPolicy;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import com.scnu.interview_guide.modules.auth.dto.AccountView;
import com.scnu.interview_guide.modules.auth.dto.PasswordChangeRequest;
import com.scnu.interview_guide.modules.auth.dto.ProfileUpdateRequest;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileService {
    private static final long MAX_AVATAR_SIZE = 5 * 1024 * 1024;
    private static final List<String> AVATAR_TYPES = List.of("image/jpeg", "image/png", "image/webp");

    private final AccountMapper mapper;
    private final AccountService accounts;
    private final PasswordEncoder passwords;
    private final FileStorageService storage;
    private final FileValidationService fileValidation;

    /** 获取当前账号的个人资料。 */
    public AccountView getProfile(AccountPrincipal principal) {
        return accounts.getAccountView(principal.id());
    }

    /** 修改登录账号和昵称；账号 ID 保持不变。 */
    @Transactional
    public AccountView updateProfile(AccountPrincipal principal, ProfileUpdateRequest request) {
        AccountPolicy.validateUsername(request.username());
        String username = AccountPolicy.normalizeUsername(request.username());
        String nickname = request.nickname().trim();
        if (nickname.isEmpty() || nickname.length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "昵称长度须为 1–64 个字符");
        }

        try {
            AccountEntity account = requireAccount(principal.id());
            AccountEntity duplicate = mapper.selectOne(Wrappers.<AccountEntity>lambdaQuery()
                    .eq(AccountEntity::getUsername, username));
            if (duplicate != null && !duplicate.getId().equals(account.getId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "该账号已被使用");
            }
            account.setUsername(username);
            account.setNickname(nickname);
            account.setUpdatedAt(LocalDateTime.now());
            if (mapper.updateById(account) != 1) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新个人资料失败");
            }
            return accounts.getAccountView(account.getId());
        } catch (DuplicateKeyException error) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "该账号已被使用");
        }
    }

    /** 校验当前密码后更新密码，并递增会话版本使其他登录失效。 */
    @Transactional
    public void changePassword(AccountPrincipal principal, PasswordChangeRequest request) {
        AccountEntity account = requireAccount(principal.id());
        boolean currentMatches = utf8Bytes(request.currentPassword()) <= 72
                && passwords.matches(request.currentPassword(), account.getPasswordHash());
        if (!currentMatches) throw new BusinessException(ErrorCode.UNAUTHORIZED, "当前密码不正确");
        AccountPolicy.validateNewPassword(request.newPassword());

        account.setPasswordHash(passwords.encode(request.newPassword()));
        account.setSessionVersion(account.getSessionVersion() + 1);
        account.setUpdatedAt(LocalDateTime.now());
        if (mapper.updateById(account) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新密码失败");
        }
    }

    /** 上传新头像并在资料更新成功后清理旧对象。 */
    public AccountView updateAvatar(AccountPrincipal principal, MultipartFile file) {
        fileValidation.validateFile(file, MAX_AVATAR_SIZE, "头像");
        String contentType = detectAvatarType(file);
        fileValidation.validateContentTypeByList(contentType, AVATAR_TYPES,
                "头像仅支持 JPG、PNG 或 WebP 图片");

        AccountEntity account = requireAccount(principal.id());
        String previousKey = account.getAvatarKey();
        String newKey = storage.uploadAvatar(file, contentType);
        account.setAvatarKey(newKey);
        account.setAvatarContentType(contentType);
        account.setAvatarVersion(account.getAvatarVersion() + 1);
        account.setUpdatedAt(LocalDateTime.now());
        try {
            if (mapper.updateById(account) != 1) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存头像信息失败");
            }
        } catch (RuntimeException saveError) {
            try {
                storage.deleteAvatar(newKey);
            } catch (RuntimeException cleanupError) {
                saveError.addSuppressed(cleanupError);
                log.error("保存头像信息失败后的新文件清理失败", ErrorLogSanitizer.forLogging(cleanupError));
            }
            throw saveError;
        }
        deletePreviousAvatar(previousKey);
        return accounts.getAccountView(account.getId());
    }

    /** 清除当前账号头像。 */
    public AccountView deleteAvatar(AccountPrincipal principal) {
        AccountEntity account = requireAccount(principal.id());
        String previousKey = account.getAvatarKey();
        if (previousKey == null) return accounts.getAccountView(account.getId());

        account.setAvatarKey(null);
        account.setAvatarContentType(null);
        account.setAvatarVersion(account.getAvatarVersion() + 1);
        account.setUpdatedAt(LocalDateTime.now());
        if (mapper.updateById(account) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "清除头像失败");
        }
        deletePreviousAvatar(previousKey);
        return accounts.getAccountView(account.getId());
    }

    /** 下载当前账号的私有头像。 */
    public AvatarContent downloadAvatar(AccountPrincipal principal) {
        AccountEntity account = requireAccount(principal.id());
        if (account.getAvatarKey() == null || account.getAvatarContentType() == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "头像不存在");
        }
        return new AvatarContent(storage.downloadFile(account.getAvatarKey()), account.getAvatarContentType());
    }

    private AccountEntity requireAccount(Long id) {
        AccountEntity account = mapper.selectById(id);
        if (account == null || !account.isEnabled()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号不可用，请重新登录");
        }
        return account;
    }

    private String detectAvatarType(MultipartFile file) {
        try (var input = file.getInputStream()) {
            return new Tika().detect(input, file.getOriginalFilename());
        } catch (IOException error) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "无法读取头像文件");
        }
    }

    private void deletePreviousAvatar(String fileKey) {
        if (fileKey == null) return;
        try {
            storage.deleteAvatar(fileKey);
        } catch (RuntimeException error) {
            log.error("头像替换后的旧文件清理失败", ErrorLogSanitizer.forLogging(error));
        }
    }

    private int utf8Bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    public record AvatarContent(byte[] bytes, String contentType) {}
}
