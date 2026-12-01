package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.common.web.media.ManagedFileClient;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.UserDataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 违规头像重置业务测试（台账 B4）。
 *
 * <p>锁定五条边界：重置的防自我操作、未设置头像返回 409、成功路径先封内容后清列
 * 并以原文件键审计、文件服务失败整体可重试、并发处置可见地失败。
 * 封禁按内容生效的语义由文件服务侧测试兜住，
 * 这里只验证用户服务按正确顺序调用了它。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplAvatarResetTest {

    private static final Long OPERATOR_ID = 1L;
    private static final Long TARGET_USER_ID = 9L;
    private static final String OLD_FILE_KEY = "0123456789abcdef0123456789abcdef";

    @Mock
    private UserMapper userMapper;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private UserDataScopeService userDataScopeService;

    @Mock
    private ManagementAuditLogger auditLogger;

    @Mock
    private ManagedFileClient managedFileClient;

    private UserServiceImpl userService;

    @BeforeEach
    void setUp() {
        userService = new UserServiceImpl(
                passwordEncoder,
                userDataScopeService,
                auditLogger,
                org.mockito.Mockito.mock(com.hbue.ordering.user.service.EmailVerification.class),
                org.mockito.Mockito.mock(com.hbue.ordering.user.service.EmailOwnershipService.class),
                managedFileClient);
        ReflectionTestUtils.setField(userService, "baseMapper", userMapper);
    }

    /**
     * 组装一个设置了自定义头像的目标账号。
     */
    private UserDO targetWithAvatar() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setAvatarFileKey(OLD_FILE_KEY);
        target.setStatus(1);
        return target;
    }

    /**
     * 不能对本人执行头像处置：防自我操作硬约束，不查库不调文件服务。
     */
    @Test
    void shouldRejectSelfAvatarReset() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.resetUserAvatar(OPERATOR_ID, OPERATOR_ID)
        );

        assertEquals(CommonErrorCode.FORBIDDEN.code(), exception.getErrorCode().code());
        verify(userMapper, never()).selectAdministrationForUpdate(any());
        verify(managedFileClient, never()).banAndDeleteContent(anyString(), anyString(), any());
    }

    /**
     * 未设置自定义头像时返回 409，不调文件服务、不清列、不审计。
     */
    @Test
    void shouldRejectWhenAvatarAbsent() {
        UserDO target = targetWithAvatar();
        target.setAvatarFileKey(null);
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(target);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID)
        );

        assertEquals(CommonErrorCode.CONFLICT.code(), exception.getErrorCode().code());
        verify(managedFileClient, never()).banAndDeleteContent(anyString(), anyString(), any());
        verify(userMapper, never()).clearAvatarFileKey(any(), anyString());
        verify(auditLogger, never()).record(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    /**
     * 成功路径：先封内容并删文件，再条件清列，审计记录原文件键。
     * 顺序断言是关键——反过来会留下「列清了、内容没封住」的复活窗口。
     */
    @Test
    void shouldBanBeforeClearOnSuccess() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(1);

        userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID);

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(managedFileClient, userMapper);
        inOrder.verify(managedFileClient).banAndDeleteContent(
                eq(OLD_FILE_KEY), anyString(), eq(OPERATOR_ID));
        inOrder.verify(userMapper).clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY);

        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_AVATAR_RESET"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq(OLD_FILE_KEY),
                eq(""),
                eq(true)
        );
    }

    /**
     * 文件服务封禁失败时异常上抛：本地列未清，可整体重试；不写审计。
     */
    @Test
    void shouldPropagateFileServiceFailure() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        org.mockito.Mockito.doThrow(new BusinessException(
                CommonErrorCode.SERVICE_UNAVAILABLE, "文件服务暂不可用"))
                .when(managedFileClient).banAndDeleteContent(anyString(), anyString(), any());

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID)
        );

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(userMapper, never()).clearAvatarFileKey(any(), anyString());
        verify(auditLogger, never()).record(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    /**
     * 并发处置：条件更新带旧文件键，另一方已清列时本方可见地失败。
     */
    @Test
    void shouldFailVisiblyOnConcurrentReset() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(0);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID)
        );

        assertEquals(CommonErrorCode.CONFLICT.code(), exception.getErrorCode().code());
        verify(auditLogger, never()).record(any(), any(), any(), any(), any(), any(), anyBoolean());
    }
}
