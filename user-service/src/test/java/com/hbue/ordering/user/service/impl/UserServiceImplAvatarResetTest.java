package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.user.service.NicknameBlacklistService;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.common.web.media.ManagedFileClient;
import com.hbue.ordering.user.client.ViolationWarningClient;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.mapper.UserViolationMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.model.UserViolationDO;
import com.hbue.ordering.user.service.UserDataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 违规头像重置与处罚升级制业务测试（台账 B4 + 违规处置方案 §3）。
 *
 * <p>锁定边界：重置的防自我操作、未设置头像返回 409、成功路径先封内容后清列并以
 * 原文件键审计、文件服务失败整体可重试、并发处置可见地失败；升级制的首违警告、
 * 30 天内再犯自动封 7 天、目标已封禁降级为警告、最后管理员保护降级为警告、
 * 通知失败不阻断处罚。封禁按内容生效的语义由文件服务侧测试兜住，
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
    private UserViolationMapper violationMapper;

    @Mock
    private ViolationWarningClient violationWarningClient;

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
                managedFileClient,
                violationMapper,
                violationWarningClient,
                "test-internal-token", org.mockito.Mockito.mock(NicknameBlacklistService.class));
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
        target.setRoleCode("CUSTOMER");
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
     * 未设置自定义头像时返回 409，不调文件服务、不清列、不审计、不进升级制。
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
        verify(violationMapper, never()).countRecentViolations(any(), anyString());
        verify(violationMapper, never()).insert(any(UserViolationDO.class));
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

        InOrder inOrder = inOrder(managedFileClient, userMapper);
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
     * 文件服务封禁失败时异常上抛：本地列未清，可整体重试；不写审计、不进升级制。
     */
    @Test
    void shouldPropagateFileServiceFailure() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        doThrow(new BusinessException(
                CommonErrorCode.SERVICE_UNAVAILABLE, "文件服务暂不可用"))
                .when(managedFileClient).banAndDeleteContent(anyString(), anyString(), any());

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID)
        );

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(userMapper, never()).clearAvatarFileKey(any(), anyString());
        verify(auditLogger, never()).record(any(), any(), any(), any(), any(), any(), anyBoolean());
        verify(violationMapper, never()).insert(any(UserViolationDO.class));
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
        verify(violationMapper, never()).insert(any(UserViolationDO.class));
    }

    /**
     * 升级制首违：30 天窗口内无前科 → 处罚 WARN，只发警告通知，不写封禁更新。
     */
    @Test
    void shouldWarnOnFirstViolation() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(1);
        when(violationMapper.countRecentViolations(TARGET_USER_ID, "AVATAR")).thenReturn(0L);

        userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID);

        // 只记账前科，不封号。
        ArgumentCaptor<UserViolationDO> captor = ArgumentCaptor.forClass(UserViolationDO.class);
        verify(violationMapper).insert(captor.capture());
        assertEquals("WARN", captor.getValue().getAction());
        assertEquals("AVATAR", captor.getValue().getType());
        assertEquals(OLD_FILE_KEY, captor.getValue().getDetail());
        verify(userMapper, never()).update(any(), any());
        // 无事务同步时警告同步发送：接收人、幂等事件与正文都已带上。
        verify(violationWarningClient).sendViolationWarning(
                eq("test-internal-token"), any());
        verify(auditLogger, never()).record(
                eq(OPERATOR_ID), eq("USER_STATUS_UPDATE"), any(), any(), any(), any(), anyBoolean());
    }

    /**
     * 升级制再犯：30 天窗口内已有前科 → 自动封 7 天（status=0 + banned_until 更新），
     * 以管理员身份写 USER_STATUS_UPDATE 审计且新值注明自动量刑，前科记账 AUTO_BAN_7D。
     */
    @Test
    void shouldAutoBanOnRepeatViolation() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(1);
        when(violationMapper.countRecentViolations(TARGET_USER_ID, "AVATAR")).thenReturn(1L);

        userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID);

        // 自动封禁走条件更新；头像清列与封禁更新是两次独立 update。
        verify(userMapper).update(eq(null), any());
        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_STATUS_UPDATE"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq("1"),
                anyString(),
                eq(true)
        );
        ArgumentCaptor<String> auditValue = ArgumentCaptor.forClass(String.class);
        verify(auditLogger).record(
                eq(OPERATOR_ID), eq("USER_STATUS_UPDATE"), eq("USER"), eq(TARGET_USER_ID),
                eq("1"), auditValue.capture(), eq(true));
        org.junit.jupiter.api.Assertions.assertTrue(
                auditValue.getValue().startsWith("0:") && auditValue.getValue().endsWith(":AUTO_BAN_7D"),
                "审计新值应为 0:截止时间:AUTO_BAN_7D，实际：" + auditValue.getValue());

        ArgumentCaptor<UserViolationDO> captor = ArgumentCaptor.forClass(UserViolationDO.class);
        verify(violationMapper).insert(captor.capture());
        assertEquals("AUTO_BAN_7D", captor.getValue().getAction());
    }

    /**
     * 目标已处于封禁状态时自动量刑降级为警告：再写封禁会把既有量刑（含永久）覆盖成 7 天。
     */
    @Test
    void shouldDowngradeToWarnWhenTargetAlreadyBanned() {
        UserDO target = targetWithAvatar();
        target.setStatus(0);
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(target);
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(1);
        when(violationMapper.countRecentViolations(TARGET_USER_ID, "AVATAR")).thenReturn(1L);

        userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID);

        // 只有头像清列这一次 update，没有封禁更新。
        verify(userMapper).clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY);
        verify(userMapper, never()).update(eq(null), any());
        ArgumentCaptor<UserViolationDO> captor = ArgumentCaptor.forClass(UserViolationDO.class);
        verify(violationMapper).insert(captor.capture());
        assertEquals("WARN", captor.getValue().getAction());
    }

    /**
     * 硬约束③在升级制同样生效：目标是最后一个启用的系统管理员时自动封禁降级为警告。
     */
    @Test
    void shouldDowngradeToWarnForLastEnabledSystemAdmin() {
        UserDO target = targetWithAvatar();
        target.setRoleCode("SYSTEM_ADMIN");
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(target);
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(1);
        when(violationMapper.countRecentViolations(TARGET_USER_ID, "AVATAR")).thenReturn(1L);
        when(userMapper.selectCount(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(1L);

        userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID);

        verify(userMapper, never()).update(eq(null), any());
        ArgumentCaptor<UserViolationDO> captor = ArgumentCaptor.forClass(UserViolationDO.class);
        verify(violationMapper).insert(captor.capture());
        assertEquals("WARN", captor.getValue().getAction());
    }

    /**
     * 通知失败不阻断（方案 §3.3）：警告通知抛异常时处罚照常完成，前科已记账、无异常上抛。
     */
    @Test
    void shouldNotFailWhenNotificationFails() {
        when(userMapper.selectAdministrationForUpdate(TARGET_USER_ID)).thenReturn(targetWithAvatar());
        when(userMapper.clearAvatarFileKey(TARGET_USER_ID, OLD_FILE_KEY)).thenReturn(1);
        when(violationMapper.countRecentViolations(TARGET_USER_ID, "AVATAR")).thenReturn(0L);
        doThrow(new RuntimeException("通知服务不可用"))
                .when(violationWarningClient).sendViolationWarning(anyString(), any());

        // 不抛异常即通过：通知失败被吞掉，处罚已生效。
        userService.resetUserAvatar(OPERATOR_ID, TARGET_USER_ID);

        verify(violationMapper).insert(any(UserViolationDO.class));
    }
}
