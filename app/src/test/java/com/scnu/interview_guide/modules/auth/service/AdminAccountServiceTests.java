package com.scnu.interview_guide.modules.auth.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.infrastructure.file.FileStorageService;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import com.scnu.interview_guide.modules.auth.security.AccountPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminAccountServiceTests {
    @Mock AccountMapper mapper;
    @Mock AccountService accounts;
    @Mock FileStorageService storage;

    private AdminAccountService service;

    @BeforeEach
    void setUp() {
        service = new AdminAccountService(mapper, accounts, storage);
    }

    @Test
    void administratorCannotDisableOwnAccount() {
        var current = new AccountPrincipal(7L, AccountRole.ADMIN, 0);

        assertThatThrownBy(() -> service.setEnabled(current, 7L, false))
                .isInstanceOf(BusinessException.class)
                .hasMessage("不能停用当前管理员账号");

        verifyNoInteractions(mapper, accounts);
    }

    @Test
    void disablingAnotherAccountIncrementsItsSessionVersion() {
        var current = new AccountPrincipal(7L, AccountRole.ADMIN, 0);
        var target = new AccountEntity();
        target.setId(8L);
        target.setUsername("candidate_1");
        target.setNickname("用户candidate_1");
        target.setRole(AccountRole.CANDIDATE);
        target.setEnabled(true);
        target.setSessionVersion(3L);
        when(mapper.selectById(8L)).thenReturn(target);
        when(mapper.updateById(target)).thenReturn(1);

        var result = service.setEnabled(current, 8L, false);

        assertThat(result.enabled()).isFalse();
        assertThat(target.getSessionVersion()).isEqualTo(4L);
        verify(mapper).updateById(target);
    }

    @Test
    void administratorCannotDeleteOwnAccount() {
        var current = new AccountPrincipal(7L, AccountRole.ADMIN, 0);

        assertThatThrownBy(() -> service.deleteAccount(current, 7L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("不能删除当前管理员账号");

        verifyNoInteractions(mapper, accounts, storage);
    }

    @Test
    void administratorCanDeleteAnotherAccount() {
        var current = new AccountPrincipal(7L, AccountRole.ADMIN, 0);
        var target = new AccountEntity();
        target.setId(8L);
        target.setUsername("hr_1");
        target.setRole(AccountRole.HR);
        when(mapper.selectOne(any())).thenReturn(target);
        when(mapper.deleteById(8L)).thenReturn(1);

        service.deleteAccount(current, 8L);

        verify(mapper).deleteById(8L);
    }

    @Test
    void avatarIsRemovedOnlyAfterAccountDeletionCommits() {
        var current = new AccountPrincipal(7L, AccountRole.ADMIN, 0);
        var target = new AccountEntity();
        target.setId(8L);
        target.setUsername("hr_1");
        target.setRole(AccountRole.HR);
        target.setAvatarKey("hireu/avatars/8/profile.png");
        when(mapper.selectOne(any())).thenReturn(target);
        when(mapper.deleteById(8L)).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();

        try {
            service.deleteAccount(current, 8L);
            verify(storage, never()).deleteAvatar(target.getAvatarKey());

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);

            verify(storage).deleteAvatar(target.getAvatarKey());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
