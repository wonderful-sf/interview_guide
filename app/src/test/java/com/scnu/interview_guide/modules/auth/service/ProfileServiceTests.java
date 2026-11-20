package com.scnu.interview_guide.modules.auth.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.scnu.interview_guide.modules.auth.dto.AccountView;
import com.scnu.interview_guide.modules.auth.dto.ProfileUpdateRequest;
import com.scnu.interview_guide.modules.auth.dto.PasswordChangeRequest;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProfileServiceTests {
    @Mock AccountMapper mapper;
    @Mock AccountService accounts;
    @Mock PasswordEncoder passwords;
    @Mock FileStorageService storage;

    private ProfileService service;
    private AccountEntity account;

    @BeforeAll
    static void initializeMapperMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "unit-test"),
                AccountEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new ProfileService(mapper, accounts, passwords, storage, new FileValidationService());
        account = new AccountEntity();
        account.setId(11L);
        account.setUsername("old_name");
        account.setNickname("用户old_name");
        account.setPasswordHash("old-hash");
        account.setRole(AccountRole.CANDIDATE);
        account.setEnabled(true);
        account.setSessionVersion(2L);
        account.setAvatarVersion(0L);
    }

    @Test
    void profileUpdateNormalizesAccountNameAndKeepsStableId() {
        AccountEntity saved = new AccountEntity();
        saved.setId(11L);
        saved.setUsername("new_name");
        saved.setNickname("新的昵称");
        saved.setEnabled(true);
        saved.setPhone("13800138000");
        saved.setWechat("faj_wechat");
        saved.setGreetingMessage("你好，欢迎沟通。");
        when(mapper.selectById(11L)).thenReturn(account, saved);
        when(mapper.update(isNull(), any())).thenReturn(1);
        when(accounts.getAccountView(11L)).thenReturn(new AccountView(
                11L, "new_name", "新的昵称", AccountRole.CANDIDATE, null));

        var result = service.updateProfile(new AccountPrincipal(11L, AccountRole.CANDIDATE, 2),
                new ProfileUpdateRequest("New_Name", "新的昵称", "13800138000", "faj_wechat", "你好，欢迎沟通。"));

        assertThat(result.id()).isEqualTo(11L);
        assertThat(result.username()).isEqualTo("new_name");
        assertThat(result.phone()).isEqualTo("13800138000");
        assertThat(result.wechat()).isEqualTo("faj_wechat");
        assertThat(result.greetingMessage()).isEqualTo("你好，欢迎沟通。");
        verify(mapper).update(isNull(), argThat(update ->
                update.getSqlSet().contains("phone=") && update.getSqlSet().contains("wechat=")));
    }

    @Test
    void passwordChangeUpdatesHashAndRevokesOtherSessions() {
        when(mapper.selectById(11L)).thenReturn(account);
        when(passwords.matches("old-password", "old-hash")).thenReturn(true);
        when(passwords.encode("Ab1234")).thenReturn("new-hash");
        when(mapper.updateById(account)).thenReturn(1);

        service.changePassword(new AccountPrincipal(11L, AccountRole.CANDIDATE, 2),
                new PasswordChangeRequest("old-password", "Ab1234"));

        assertThat(account.getPasswordHash()).isEqualTo("new-hash");
        assertThat(account.getSessionVersion()).isEqualTo(3L);
        verify(mapper).updateById(account);
    }

    @Test
    void passwordChangeRejectsIncorrectCurrentPassword() {
        when(mapper.selectById(11L)).thenReturn(account);
        when(passwords.matches("wrong-password", "old-hash")).thenReturn(false);

        assertThatThrownBy(() -> service.changePassword(
                new AccountPrincipal(11L, AccountRole.CANDIDATE, 2),
                new PasswordChangeRequest("wrong-password", "Ab1234")))
                .hasMessage("当前密码不正确");

        verify(mapper, org.mockito.Mockito.never()).updateById(any(AccountEntity.class));
    }
}
