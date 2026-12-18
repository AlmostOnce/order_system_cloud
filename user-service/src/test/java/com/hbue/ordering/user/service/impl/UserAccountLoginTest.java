package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.user.service.NicknameBlacklistService;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.user.api.dto.UserPasswordVerifyCommand;
import com.hbue.ordering.user.api.dto.UserRegisterCommand;
import com.hbue.ordering.user.api.error.UserErrorCode;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.UserDataScopeService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 验证登录标识、密码和新注册账户号，不依赖远程服务。
 */
class UserAccountLoginTest {
    private final UserMapper mapper = mock(UserMapper.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final com.hbue.ordering.user.service.EmailOwnershipService ownership = mock(com.hbue.ordering.user.service.EmailOwnershipService.class);
    private final UserServiceImpl service = new UserServiceImpl(passwords,
            mock(UserDataScopeService.class), mock(ManagementAuditLogger.class),
            mock(com.hbue.ordering.user.service.EmailVerification.class), ownership,
            org.mockito.Mockito.mock(com.hbue.ordering.common.web.media.ManagedFileClient.class),
            org.mockito.Mockito.mock(com.hbue.ordering.user.mapper.UserViolationMapper.class),
            org.mockito.Mockito.mock(com.hbue.ordering.user.client.ViolationWarningClient.class),
            "test-internal-token", org.mockito.Mockito.mock(NicknameBlacklistService.class));

    UserAccountLoginTest() {
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
    }

    @Test
    void shouldAuthenticateNumberAndNormalizedEmailWithPassword() {
        UserDO user = new UserDO();
        user.setUserNo("1234567890");
        user.setStatus(1);
        user.setPasswordHash("hash");
        when(mapper.selectByAccountForLogin(anyString())).thenReturn(user);
        when(passwords.matches("password", "hash")).thenReturn(true);
        for (String account : new String[]{"1234567890", " USER@Example.com "}) {
            UserPasswordVerifyCommand command = new UserPasswordVerifyCommand();
            command.setAccount(account);
            command.setPassword("password");
            assertEquals("1234567890", service.authenticate(command).getUserNo());
        }
        verify(mapper).selectByAccountForLogin("user@example.com");
        UserPasswordVerifyCommand wrong = new UserPasswordVerifyCommand();
        wrong.setAccount("1234567890");
        wrong.setPassword("incorrect");
        assertThrows(BusinessException.class, () -> service.authenticate(wrong));
    }

    /**
     * 惰性解封（违规处置方案 §2.3）：封禁已到期的账号登录时自动恢复并放行本次登录。
     */
    @Test
    void shouldReleaseExpiredBanAndAuthenticateOnLogin() {
        UserDO banned = new UserDO();
        banned.setUserId(9L);
        banned.setUserNo("1234567890");
        banned.setStatus(0);
        banned.setPasswordHash("hash");
        UserDO released = new UserDO();
        released.setUserNo("1234567890");
        released.setStatus(1);
        released.setPasswordHash("hash");
        when(mapper.selectByAccountForLogin("1234567890")).thenReturn(banned, released);
        when(mapper.releaseExpiredBan(9L)).thenReturn(1);
        when(passwords.matches("password", "hash")).thenReturn(true);

        UserPasswordVerifyCommand command = new UserPasswordVerifyCommand();
        command.setAccount("1234567890");
        command.setPassword("password");
        assertEquals("1234567890", service.authenticate(command).getUserNo());
        verify(mapper).releaseExpiredBan(9L);
    }

    /**
     * 惰性解封：封禁未到期（条件更新返回 0）时维持拒绝，且不泄露"账号被封"的细节。
     */
    @Test
    void shouldRejectLoginWhenBanNotExpired() {
        UserDO banned = new UserDO();
        banned.setUserId(9L);
        banned.setUserNo("1234567890");
        banned.setStatus(0);
        banned.setPasswordHash("hash");
        when(mapper.selectByAccountForLogin("1234567890")).thenReturn(banned);
        when(mapper.releaseExpiredBan(9L)).thenReturn(0);

        UserPasswordVerifyCommand command = new UserPasswordVerifyCommand();
        command.setAccount("1234567890");
        command.setPassword("password");
        assertThrows(BusinessException.class, () -> service.authenticate(command));
        verify(passwords, never()).matches(anyString(), anyString());
    }

    @Test
    void shouldRegisterEmailAndAssignIndependentNumber() {
        // Mockito对Long默认返回0，必须明确模拟数据库“用户号未占用”的null结果。
        when(mapper.selectIdByUserNo(anyString())).thenReturn(null);
        UserRegisterCommand command = new UserRegisterCommand();
        command.setEmailVerificationToken("a".repeat(64));
        command.setUsername("校园用户");
        command.setEmail(" USER@Example.com ");
        command.setPassword("password");
        when(passwords.encode("password")).thenReturn("hash");
        when(mapper.insert(any(UserDO.class))).thenReturn(1);
        var result = service.register(command);
        assertTrue(result.getUserNo().matches("[1-9][0-9]{9}"));
        ArgumentCaptor<UserDO> saved = ArgumentCaptor.forClass(UserDO.class);
        verify(mapper).insert(saved.capture());
        assertEquals("user@example.com", saved.getValue().getEmail());
        assertEquals("hash", saved.getValue().getPasswordHash());
        assertNotNull(saved.getValue().getEmailVerifiedAt());
        assertTrue(result.isEmailVerified());
    }

    @Test
    void invalidRegistrationProofCannotCreateAccountOrHashPassword() {
        var command = new UserRegisterCommand();
        command.setUsername("校园用户");
        command.setEmail("user@example.com");
        command.setPassword("password");
        command.setEmailVerificationToken("a".repeat(64));
        doThrow(new BusinessException(com.hbue.ordering.common.core.error.CommonErrorCode.BAD_REQUEST, "验证凭据无效"))
                .when(ownership).consumeRegistration("user@example.com", "a".repeat(64));
        assertThrows(BusinessException.class, () -> service.register(command));
        verify(mapper, never()).insert(any(UserDO.class));
        verifyNoInteractions(passwords);
    }

    /**
     * 昵称冲突与邮箱冲突必须返回不同的码。
     *
     * <p>注册页有两个输入框，只有区分命中哪一栏，前端才能把错误定位到具体字段。</p>
     */
    @Test
    void shouldReportUsernameAndEmailConflictSeparately() {
        UserDO occupied = new UserDO();
        occupied.setUsername("校园用户");
        occupied.setEmail("taken@example.com");

        when(mapper.selectByUsername("校园用户")).thenReturn(occupied);
        BusinessException usernameError = assertThrows(BusinessException.class,
                () -> service.register(registerCommand("校园用户", "new@example.com")));
        assertEquals(UserErrorCode.USERNAME_TAKEN, usernameError.getErrorCode());

        reset(mapper);
        when(mapper.selectByEmail("taken@example.com")).thenReturn(occupied);
        BusinessException emailError = assertThrows(BusinessException.class,
                () -> service.register(registerCommand("另一个昵称", "TAKEN@example.com")));
        assertEquals(UserErrorCode.EMAIL_TAKEN, emailError.getErrorCode());
        // 邮箱查重必须用小写规范化后的值，否则大小写变体可以注册出重复邮箱。
        verify(mapper).selectByEmail("taken@example.com");
    }

    /**
     * 并发注册时唯一键冲突要还原成具体字段，而不是笼统的「已存在」。
     */
    @Test
    void duplicateKeyOnRegistrationShouldStillNameTheConflictingField() {
        // Mockito 对 Long 默认返回 0，必须显式模拟「用户号未被占用」才能走到 insert。
        when(mapper.selectIdByUserNo(anyString())).thenReturn(null);
        when(mapper.insert(any(UserDO.class))).thenThrow(new org.springframework.dao.DuplicateKeyException(
                "Duplicate entry 'taken@example.com' for key 'users.email'"));
        when(mapper.selectByEmail("taken@example.com")).thenReturn(new UserDO());
        when(passwords.encode(anyString())).thenReturn("hash");
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.register(registerCommand("校园用户", "taken@example.com")));
        assertEquals(UserErrorCode.EMAIL_TAKEN, error.getErrorCode());
    }

    /**
     * 构造注册命令。
     *
     * @param username 昵称
     * @param email    邮箱
     * @return 注册命令
     */
    private UserRegisterCommand registerCommand(String username, String email) {
        UserRegisterCommand command = new UserRegisterCommand();
        command.setUsername(username);
        command.setEmail(email);
        command.setPassword("password");
        command.setEmailVerificationToken("a".repeat(64));
        return command;
    }
}
