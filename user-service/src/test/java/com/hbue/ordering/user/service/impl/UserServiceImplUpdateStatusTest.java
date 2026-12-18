package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.user.service.NicknameBlacklistService;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.user.client.ViolationWarningClient;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.mapper.UserViolationMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.UserDataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 用户账号封禁/解封业务测试（违规处置方案 §2）。
 *
 * <p>覆盖：目标状态合法性、解封携带截止时间 400、封禁截止时间在过去 400、
 * 永久封禁（banned_until 为 NULL）、解封清空历史截止时间、硬约束③最后管理员保护、
 * 幂等返回与审计新值带量刑。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplUpdateStatusTest {

    private static final Long OPERATOR_ID = 1L;
    private static final Long TARGET_USER_ID = 9L;

    @Mock
    private UserMapper userMapper;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private UserDataScopeService userDataScopeService;

    @Mock
    private ManagementAuditLogger auditLogger;

    private UserServiceImpl userService;

    @BeforeEach
    void setUp() {
        userService = new UserServiceImpl(
                passwordEncoder,
                userDataScopeService,
                auditLogger,
                org.mockito.Mockito.mock(com.hbue.ordering.user.service.EmailVerification.class)
                , org.mockito.Mockito.mock(com.hbue.ordering.user.service.EmailOwnershipService.class)
                , org.mockito.Mockito.mock(com.hbue.ordering.common.web.media.ManagedFileClient.class)
                , org.mockito.Mockito.mock(UserViolationMapper.class)
                , org.mockito.Mockito.mock(ViolationWarningClient.class)
                , "test-internal-token", org.mockito.Mockito.mock(NicknameBlacklistService.class));
        ReflectionTestUtils.setField(userService, "baseMapper", userMapper);
    }

    /**
     * 目标状态不是 0/1 时返回参数错误，且不查询数据库。
     */
    @Test
    void shouldRejectInvalidStatus() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.updateUserStatus(
                        OPERATOR_ID,
                        TARGET_USER_ID,
                        2,
                        null
                )
        );

        assertEquals(CommonErrorCode.BAD_REQUEST.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).selectNotDeletedById(any());
    }

    /**
     * 解封携带截止时间返回参数错误：解封语义就是立即恢复，带上时间说明调用方语义混乱。
     */
    @Test
    void shouldRejectUnbanWithBannedUntil() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.updateUserStatus(
                        OPERATOR_ID,
                        TARGET_USER_ID,
                        1,
                        LocalDateTime.now().plusDays(1)
                )
        );

        assertEquals(CommonErrorCode.BAD_REQUEST.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).selectNotDeletedById(any());
    }

    /**
     * 封禁截止时间在过去返回参数错误：量刑必须指向未来。
     */
    @Test
    void shouldRejectBanWithPastDeadline() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.updateUserStatus(
                        OPERATOR_ID,
                        TARGET_USER_ID,
                        0,
                        LocalDateTime.now().minusMinutes(1)
                )
        );

        assertEquals(CommonErrorCode.BAD_REQUEST.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).selectNotDeletedById(any());
    }

    /**
     * 目标用户不存在（或已删除）时返回资源不存在。
     */
    @Test
    void shouldReturnNotFoundWhenTargetUserMissing() {
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(null);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.updateUserStatus(
                        OPERATOR_ID,
                        TARGET_USER_ID,
                        0,
                        null
                )
        );

        assertEquals(CommonErrorCode.NOT_FOUND.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).update(any(), any());
    }

    /**
     * 目标状态与当前一致时幂等返回，不写库也不审计。
     */
    @Test
    void shouldBeIdempotentWhenStatusUnchanged() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("CUSTOMER");
        target.setStatus(1);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(target);

        userService.updateUserStatus(OPERATOR_ID, TARGET_USER_ID, 1, null);

        verify(userMapper, never()).update(any(), any());
        verify(auditLogger, never()).record(
                any(), any(), any(), any(), any(), any(), anyBoolean()
        );
    }

    /**
     * 硬约束③：封禁最后一个启用的系统管理员时返回状态冲突。
     */
    @Test
    void shouldRejectBanningLastEnabledSystemAdmin() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("SYSTEM_ADMIN");
        target.setStatus(1);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(target);
        when(userMapper.selectCount(any(Wrapper.class)))
                .thenReturn(1L);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.updateUserStatus(
                        OPERATOR_ID,
                        TARGET_USER_ID,
                        0,
                        LocalDateTime.now().plusDays(7)
                )
        );

        assertEquals(CommonErrorCode.CONFLICT.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).update(any(), any());
        verify(auditLogger, never()).record(
                any(), any(), any(), any(), any(), any(), anyBoolean()
        );
    }

    /**
     * 永久封禁（不携带截止时间）：banned_until 写 NULL，审计只写状态值。
     */
    @Test
    void shouldBanPermanentlyWithoutDeadline() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("CUSTOMER");
        target.setStatus(1);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(target);

        userService.updateUserStatus(OPERATOR_ID, TARGET_USER_ID, 0, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<UserDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper).update(eq(null), captor.capture());
        CapturedUpdate captured = captureUpdate(captor.getValue());
        // 永久封禁必须显式写 banned_until，且写入值为 NULL（参数表里出现 null 占位）。
        assertTrue(captured.sqlSet().contains("banned_until"), "永久封禁必须显式写 banned_until = NULL");
        assertTrue(captured.params().contains(null), "banned_until 的写入值必须是 NULL");
        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_STATUS_UPDATE"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq("1"),
                eq("0"),
                eq(true)
        );
    }

    /**
     * 限期封禁：审计新值形如 "0:截止时间"，能直接看出量刑。
     */
    @Test
    void shouldRecordDeadlineInAuditForTimedBan() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("CUSTOMER");
        target.setStatus(1);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(target);

        LocalDateTime deadline = LocalDateTime.now().plusDays(7);
        userService.updateUserStatus(OPERATOR_ID, TARGET_USER_ID, 0, deadline);

        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_STATUS_UPDATE"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq("1"),
                eq("0:" + deadline),
                eq(true)
        );
    }

    /**
     * 存在第二个启用的系统管理员时允许封禁。
     */
    @Test
    void shouldBanAdminWhenAnotherEnabledAdminExists() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("SYSTEM_ADMIN");
        target.setStatus(1);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(target);
        when(userMapper.selectCount(any(Wrapper.class)))
                .thenReturn(2L);

        userService.updateUserStatus(OPERATOR_ID, TARGET_USER_ID, 0, LocalDateTime.now().plusDays(1));

        verify(userMapper).update(eq(null), any());
    }

    /**
     * 解封：审计新值为状态值，且更新必须清空历史 banned_until——
     * 残留的过去时间会被登录惰性解封条件误判。
     */
    @Test
    void shouldClearBannedUntilOnUnban() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("CUSTOMER");
        target.setStatus(0);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID))
                .thenReturn(target);

        userService.updateUserStatus(OPERATOR_ID, TARGET_USER_ID, 1, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<UserDO>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper).update(eq(null), captor.capture());
        CapturedUpdate captured = captureUpdate(captor.getValue());
        assertTrue(captured.sqlSet().contains("banned_until"), "解封必须显式清空 banned_until");
        assertTrue(captured.params().contains(null), "banned_until 的清空值必须是 NULL");
        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_STATUS_UPDATE"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq("0"),
                eq("1"),
                eq(true)
        );
        // 解封普通账号无需统计系统管理员数量。
        verify(userMapper, never()).selectCount(any(Wrapper.class));
    }

    /**
     * UpdateWrapper 捕获结果：SQL SET 段文本与绑定参数值集合。
     */
    private record CapturedUpdate(String sqlSet, java.util.Collection<Object> params) {
    }

    /**
     * 从 UpdateWrapper 反射提取 SQL SET 段与参数值。
     *
     * <p>MyBatis-Plus 的 AbstractWrapper 把 set 值放在 paramNameValuePairs
     * （键形如 MPGENVAL1，与列名无关），SET 段文本在 sqlSet 字段；
     * 断言 banned_until 只能"SET 段包含列名 + 参数值含 null"两条一起验证。</p>
     */
    @SuppressWarnings("unchecked")
    private CapturedUpdate captureUpdate(Wrapper<UserDO> wrapper) {
        Class<?> clazz = wrapper.getClass();
        try {
            java.lang.reflect.Field sqlSetField = findField(clazz, "sqlSet");
            java.lang.reflect.Field paramsField = findField(clazz, "paramNameValuePairs");
            sqlSetField.setAccessible(true);
            paramsField.setAccessible(true);
            // sqlSet 在不同 MyBatis-Plus 版本中是 String 或 List<String>，统一拼成文本断言。
            Object rawSqlSet = sqlSetField.get(wrapper);
            String sqlSet = rawSqlSet instanceof java.util.List<?> list
                    ? String.join(" ", list.stream().map(String::valueOf).toList())
                    : String.valueOf(rawSqlSet);
            java.util.Map<String, Object> params =
                    (java.util.Map<String, Object>) paramsField.get(wrapper);
            assertNotNull(sqlSet);
            return new CapturedUpdate(sqlSet, params.values());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法读取 UpdateWrapper 内部状态", e);
        }
    }

    /**
     * 沿类层次向上查找字段声明（sqlSet/paramNameValuePairs 在 AbstractWrapper 上）。
     */
    private static java.lang.reflect.Field findField(Class<?> clazz, String name)
            throws NoSuchFieldException {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // 继续向父类查找
            }
        }
        throw new NoSuchFieldException(name);
    }
}
