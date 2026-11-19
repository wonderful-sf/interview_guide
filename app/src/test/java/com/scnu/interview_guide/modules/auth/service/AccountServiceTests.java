package com.scnu.interview_guide.modules.auth.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.dto.AuthDTO;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import com.scnu.interview_guide.modules.auth.mapper.AccountMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountServiceTests {
    @Mock AccountMapper mapper;
    @Mock PasswordEncoder passwords;

    private AccountService service;

    @BeforeEach
    void setUp() {
        when(passwords.encode(anyString())).thenReturn("encoded-password");
        service = new AccountService(mapper, passwords);
    }

    @Test
    void registrationAcceptsSixCharacterPassword() {
        service.register(new AuthDTO.Credentials("candidate_1", "Ab1234", AccountRole.CANDIDATE));

        verify(mapper).insert(any(AccountEntity.class));
    }

    @Test
    void registrationRejectsPasswordShorterThanSixCharacters() {
        assertThatThrownBy(() -> service.register(
                new AuthDTO.Credentials("candidate_1", "Ab123", AccountRole.CANDIDATE)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("密码至少 6 位，且 UTF-8 编码不超过 72 字节");

        verify(mapper, never()).insert(any(AccountEntity.class));
        verifyNoInteractions(mapper);
    }
}
