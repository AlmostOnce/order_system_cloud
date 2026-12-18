package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.user.service.NicknameBlacklistService;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.user.mapper.UserMapper;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 强制下线业务测试。
 *
 * <p>锁定四条边界：未登录不接受操作、目标不存在返回 404、不能对本人执行、
 * 成功时只递增凭据版本（不写 status 与 role_code）并记录前后版本号。
 * 凭据版本是下线唯一生效手段，一旦被改成"顺手停用账号"，测试应当失败。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplRevokeSessionsTest {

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
                org.mockito.Mockito.mock(com.hbue.ordering.user.service.EmailVerification.class),
                org.mockito.Mockito.mock(com.hbue.ordering.user.service.EmailOwnershipService.class),
                org.mockito.Mockito.mock(com.hbue.ordering.common.web.media.ManagedFileClient.class),
                org.mockito.Mockito.mock(com.hbue.ordering.user.mapper.UserViolationMapper.class),
                org.mockito.Mockito.mock(com.hbue.ordering.user.client.ViolationWarningClient.class),
                "test-internal-token", org.mockito.Mockito.mock(NicknameBlacklistService.class));
        ReflectionTestUtils.setField(userService, "baseMapper", userMapper);
    }

    /**
     * 操作者为空时视为未登录，不做任何数据库访问。
     */
    @Test
    void shouldRejectMissingOperator() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.revokeUserSessions(null, TARGET_USER_ID)
        );

        assertEquals(CommonErrorCode.UNAUTHORIZED.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).selectNotDeletedById(any());
    }

    /**
     * 目标用户为空时返回参数错误。
     */
    @Test
    void shouldRejectMissingTarget() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.revokeUserSessions(OPERATOR_ID, null)
        );

        assertEquals(CommonErrorCode.BAD_REQUEST.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).selectNotDeletedById(any());
    }

    /**
     * 目标账号不存在或已删除时返回资源不存在，且不写库、不记审计。
     */
    @Test
    void shouldReturnNotFoundWhenTargetMissing() {
        when(userMapper.selectNotDeletedById(TARGET_USER_ID)).thenReturn(null);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.revokeUserSessions(OPERATOR_ID, TARGET_USER_ID)
        );

        assertEquals(CommonErrorCode.NOT_FOUND.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).update(any(), any());
        verify(auditLogger, never()).record(
                any(), any(), any(), any(), any(), any(), anyBoolean()
        );
    }

    /**
     * 不能对本人执行强制下线：前端置灰只是第一道，服务端兜底拦截。
     */
    @Test
    void shouldRejectSelfRevoke() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> userService.revokeUserSessions(OPERATOR_ID, OPERATOR_ID)
        );

        assertEquals(CommonErrorCode.FORBIDDEN.code(),
                exception.getErrorCode().code());
        verify(userMapper, never()).update(any(), any());
        verify(auditLogger, never()).record(
                any(), any(), any(), any(), any(), any(), anyBoolean()
        );
    }

    /**
     * 成功时只递增凭据版本：不动 status、不动 role_code，审计记录前后版本号。
     */
    @Test
    void shouldOnlyBumpCredentialVersion() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("CUSTOMER");
        target.setStatus(1);
        target.setCredentialVersion(3L);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID)).thenReturn(target);

        userService.revokeUserSessions(OPERATOR_ID, TARGET_USER_ID);

        ArgumentCaptor<Wrapper<UserDO>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper).update(eq(null), wrapperCaptor.capture());
        String sqlSet = String.join(",", ((UpdateWrapper<UserDO>) wrapperCaptor.getValue()).getSqlSet());
        assertTrue(sqlSet.contains("credential_version = credential_version + 1"),
                "下线必须递增凭据版本，实际 SET 子句：" + sqlSet);
        // 会话失效原因标记：这是全系统唯一写该列的路径，认证服务靠它区分「被踢」与「改密」。
        assertTrue(sqlSet.contains("sessions_revoked_at"),
                "下线必须写入被踢标记（sessions_revoked_at），实际 SET 子句：" + sqlSet);
        assertTrue(!sqlSet.contains("status"), "下线不该改账号状态，实际 SET 子句：" + sqlSet);
        assertTrue(!sqlSet.contains("role_code"), "下线不该改角色，实际 SET 子句：" + sqlSet);

        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_SESSION_REVOKE"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq("3"),
                eq("4"),
                eq(true)
        );
    }

    /**
     * 凭据版本为 null 的历史数据按 0 处理，避免空指针。
     */
    @Test
    void shouldTreatNullVersionAsZero() {
        UserDO target = new UserDO();
        target.setUserId(TARGET_USER_ID);
        target.setRoleCode("CUSTOMER");
        target.setStatus(1);
        target.setCredentialVersion(null);
        when(userMapper.selectNotDeletedById(TARGET_USER_ID)).thenReturn(target);

        userService.revokeUserSessions(OPERATOR_ID, TARGET_USER_ID);

        verify(auditLogger).record(
                eq(OPERATOR_ID),
                eq("USER_SESSION_REVOKE"),
                eq("USER"),
                eq(TARGET_USER_ID),
                eq("0"),
                eq("1"),
                eq(true)
        );
    }
}
