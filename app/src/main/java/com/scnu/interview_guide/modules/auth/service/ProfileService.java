package com.scnu.interview_guide.modules.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.scnu.interview_guide.modules.auth.AccountPolicy;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import com.scnu.interview_guide.modules.auth.dto.AccountView;
import com.scnu.interview_guide.modules.auth.dto.PasswordChangeRequest;
import com.scnu.interview_guide.modules.auth.dto.ProfileUpdateRequest;
import com.scnu.interview_guide.modules.auth.dto.ProfileView;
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
    public ProfileView getProfile(AccountPrincipal principal) {
        return toProfileView(requireAccount(principal.id()));
    }

    /** 修改资料；省略可选字段时保留原值，传入空字符串时清空。 */
    @Transactional
    public ProfileView updateProfile(AccountPrincipal principal, ProfileUpdateRequest request) {
        String username = AccountPolicy.normalizeUsername(request.username());
        String nickname = request.nickname().trim();

        try {
            AccountEntity account = requireAccount(principal.id());
            AccountEntity duplicate = mapper.selectOne(Wrappers.<AccountEntity>lambdaQuery()
                    .eq(AccountEntity::getUsername, username));
            if (duplicate != null && !duplicate.getId().equals(account.getId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "该账号已被使用");
            }
            var update = Wrappers.<AccountEntity>lambdaUpdate()
                    .eq(AccountEntity::getId, account.getId())
                    .set(AccountEntity::getUsername, username)
                    .set(AccountEntity::getNickname, nickname)
                    .set(request.phone() != null, AccountEntity::getPhone, optionalValue(request.phone()))
                    .set(request.wechat() != null, AccountEntity::getWechat, optionalValue(request.wechat()))
                    .set(request.greetingMessage() != null, AccountEntity::getGreetingMessage,
                            optionalValue(request.greetingMessage()))
                    .set(AccountEntity::getUpdatedAt, LocalDateTime.now());
            if (mapper.update(null, update) != 1) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新个人资料失败");
            }
            return toProfileView(requireAccount(principal.id()));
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

        LocalDateTime now = LocalDateTime.now();
        // 只写密码相关列，避免覆盖并发头像更新等无关字段。
        if (mapper.update(null, Wrappers.<AccountEntity>lambdaUpdate()
                .eq(AccountEntity::getId, account.getId())
                .eq(AccountEntity::isEnabled, true)
                .set(AccountEntity::getPasswordHash, passwords.encode(request.newPassword()))
                .set(AccountEntity::getSessionVersion, account.getSessionVersion() + 1)
                .set(AccountEntity::getUpdatedAt, now)) != 1) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更新密码失败");
        }
    }

    /** 上传新头像并在资料更新成功后清理旧对象。 */
    public ProfileView updateAvatar(AccountPrincipal principal, MultipartFile file) {
        fileValidation.validateFile(file, MAX_AVATAR_SIZE, "头像");
        String contentType = detectAvatarType(file);
        fileValidation.validateContentTypeByList(contentType, AVATAR_TYPES,
                "头像仅支持 JPG、PNG 或 WebP 图片");

        AccountEntity account = requireAccount(principal.id());
        String previousKey = account.getAvatarKey();
        String newKey = storage.uploadFile(file, "avatars", contentType);
        try {
            // 上传期间账号可能已停用或被改动，只写头像列，不覆盖 enabled/sessionVersion/passwordHash。
            if (!saveAvatar(account.getId(), newKey, contentType, account.getAvatarVersion() + 1)) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "保存头像信息失败");
            }
        } catch (RuntimeException saveError) {
            try {
                storage.deleteFile(newKey);
            } catch (RuntimeException cleanupError) {
                saveError.addSuppressed(cleanupError);
                log.error("保存头像信息失败后的新文件清理失败", cleanupError);
            }
            throw saveError;
        }
        deletePreviousAvatar(previousKey);
        return toProfileView(requireAccount(principal.id()));
    }

    /** 清除当前账号头像，数据库列必须真正写成 NULL 并清理旧对象。 */
    public ProfileView deleteAvatar(AccountPrincipal principal) {
        AccountEntity account = requireAccount(principal.id());
        String previousKey = account.getAvatarKey();
        if (previousKey == null) return toProfileView(account);

        if (!saveAvatar(account.getId(), null, null, account.getAvatarVersion() + 1)) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "清除头像失败");
        }
        deletePreviousAvatar(previousKey);
        return toProfileView(requireAccount(principal.id()));
    }

    /** 下载当前账号的私有头像。 */
    public AvatarContent downloadAvatar(AccountPrincipal principal) {
        return downloadAvatarForAccount(principal.id());
    }

    /** 读取已授权会话参与者的头像。 */
    public AvatarContent downloadAvatarForAccount(Long accountId) {
        AccountEntity account = requireAccount(accountId);
        if (account.getAvatarKey() == null || account.getAvatarContentType() == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "头像不存在");
        }
        return new AvatarContent(storage.downloadFile(account.getAvatarKey()), account.getAvatarContentType());
    }

    /** 只更新头像三列，账号已停用时返回 false 由调用方回滚新对象。 */
    private boolean saveAvatar(Long accountId, String avatarKey, String contentType, Long avatarVersion) {
        return mapper.update(null, Wrappers.<AccountEntity>lambdaUpdate()
                .eq(AccountEntity::getId, accountId)
                .eq(AccountEntity::isEnabled, true)
                .set(AccountEntity::getAvatarKey, avatarKey)
                .set(AccountEntity::getAvatarContentType, contentType)
                .set(AccountEntity::getAvatarVersion, avatarVersion)
                .set(AccountEntity::getUpdatedAt, LocalDateTime.now())) == 1;
    }

    private AccountEntity requireAccount(Long id) {
        AccountEntity account = mapper.selectById(id);
        if (account == null || !account.isEnabled()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号不可用，请重新登录");
        }
        return account;
    }

    private ProfileView toProfileView(AccountEntity account) {
        AccountView view = accounts.getAccountView(account.getId());
        return new ProfileView(view.id(), view.username(), view.nickname(), view.role(), view.avatarUrl(),
                account.getPhone(), account.getWechat(), account.getGreetingMessage());
    }

    private String optionalValue(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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
            storage.deleteFile(fileKey);
        } catch (RuntimeException error) {
            log.error("头像替换后的旧文件清理失败", error);
        }
    }

    private int utf8Bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    public record AvatarContent(byte[] bytes, String contentType) {}
}
