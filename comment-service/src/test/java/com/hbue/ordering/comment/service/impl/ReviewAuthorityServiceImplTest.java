package com.hbue.ordering.comment.service.impl;

import tools.jackson.databind.ObjectMapper;
import com.hbue.ordering.comment.client.CommentScopeClient;
import com.hbue.ordering.comment.client.CommentWindowClient;
import com.hbue.ordering.comment.client.vo.CommentUserScopeVO;
import com.hbue.ordering.comment.client.vo.CommentWindowInfoVO;
import com.hbue.ordering.comment.service.ReviewAuthorityService;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.response.ApiResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 评价修改与删除的鉴权回归。
 *
 * <p>只验证"谁能改哪条评价"的判定顺序与拒绝语义，不覆盖远程调用的重试与缓存细节；
 * 测试不访问真实用户服务、商品服务或 Redis。</p>
 *
 * @author order-system
 * @date 2026-11-25
 */
class ReviewAuthorityServiceImplTest {

    /**
     * 用户数据范围客户端。
     */
    private final CommentScopeClient scopeClient = mock(CommentScopeClient.class);

    /**
     * 档口归属客户端。
     */
    private final CommentWindowClient windowClient = mock(CommentWindowClient.class);

    /**
     * Redis 操作服务。
     */
    private final RedisOperationsService redis = mock(RedisOperationsService.class);

    /**
     * 被测服务；内部令牌固定为测试值。
     */
    private final ReviewAuthorityServiceImpl authority = new ReviewAuthorityServiceImpl(
            scopeClient, windowClient, redis, new ObjectMapper(), "internal-token");

    /**
     * 作者本人可以修改自己的评价，不需要查询任何数据范围。
     */
    @Test
    void authorCanManageOwnReviewWithoutScopeLookup() {
        assertDoesNotThrow(() -> authority.requireManageable(9L, List.of("CUSTOMER"), 9L, 2L));
        verifyNoInteractions(scopeClient, windowClient, redis);
    }

    /**
     * 普通学生修改他人评价直接拒绝，且不触发远程范围查询。
     */
    @Test
    void customerCannotManageOthersReview() {
        assertThrows(BusinessException.class,
                () -> authority.requireManageable(9L, List.of("CUSTOMER"), 10L, 2L));
        verifyNoInteractions(scopeClient, windowClient);
    }

    /**
     * 系统管理员自 2026-12-04 起退出评价管理：即使传入该角色也按越权拒绝，
     * 且不触发远程范围查询。举报内容只能通过举报受理的内容快照查看。
     */
    @Test
    void systemAdminCannotManageOthersReview() {
        assertThrows(BusinessException.class,
                () -> authority.requireManageable(9L, List.of("SYSTEM_ADMIN"), 10L, 2L));
        verifyNoInteractions(scopeClient, windowClient, redis);
    }

    /**
     * 餐厅经理持有该档口所属餐厅的范围时可以操作。
     */
    @Test
    void restaurantManagerCoveredByRestaurantScopeCanManage() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(false, List.of(), List.of(3L))));
        when(windowClient.getWindow(2L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentWindowInfoVO(2L, 3L)));

        assertDoesNotThrow(() -> authority.requireManageable(9L, List.of("RESTAURANT_MANAGER"), 10L, 2L));
        verify(redis).setValue(anyString(), anyString(), any());
    }

    /**
     * 餐厅经理的范围不覆盖该档口时拒绝。
     */
    @Test
    void restaurantManagerOutsideScopeIsRejected() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(false, List.of(), List.of(4L))));
        when(windowClient.getWindow(2L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentWindowInfoVO(2L, 3L)));

        assertThrows(BusinessException.class,
                () -> authority.requireManageable(9L, List.of("RESTAURANT_MANAGER"), 10L, 2L));
    }

    /**
     * 总经理按 2026-12-30 口径恢复评价改删：平台范围覆盖全部档口，
     * 无需查询档口归属即可操作他人评价。
     */
    @Test
    void generalManagerCanManageOthersReviewWithPlatformScope() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(true, List.of(), List.of())));

        assertDoesNotThrow(() -> authority.requireManageable(9L, List.of("GENERAL_MANAGER"), 10L, 2L));
        verify(windowClient, never()).getWindow(anyLong(), anyString());
    }

    /**
     * 店主按 2026-12-30 口径退出评价改删：即使数据范围覆盖该档口也直接拒绝，
     * 且不触发远程范围查询；店主仍可在讨论隐藏接口处理违规讨论。
     */
    @Test
    void stallManagerCannotManageOthersReviewEvenWithinScope() {
        assertThrows(BusinessException.class,
                () -> authority.requireManageable(9L, List.of("STALL_MANAGER"), 10L, 2L));
        verifyNoInteractions(scopeClient, windowClient, redis);
    }

    /**
     * 同一用户同时持有店主与总经理角色时，总经理角色仍可通过平台范围管理他人评价，
     * 说明角色判断只要包含任一经理角色即可，不会因为附加角色被误拒。
     */
    @Test
    void generalManagerRoleStillWorksWhenAlsoStallManager() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(true, List.of(2L), List.of())));

        assertDoesNotThrow(() -> authority.requireManageable(9L,
                List.of("STALL_MANAGER", "GENERAL_MANAGER"), 10L, 2L));
    }

    /**
     * 管理端评价列表的角色门禁只放行餐厅经理与总经理，店主、系统管理员、普通学生
     * 以及空角色集合都直接返回 403，且不触发远程范围查询。
     */
    @Test
    void managerRoleGateOnlyAllowsRestaurantAndGeneralManagers() {
        assertDoesNotThrow(() -> authority.requireManagerRole(List.of("RESTAURANT_MANAGER")));
        assertDoesNotThrow(() -> authority.requireManagerRole(List.of("GENERAL_MANAGER")));
        // List.of() 的空列表被推断为 List<Object>，会把外层列表抬成无法赋给 List<String> 的类型；
        // 显式指定元素类型后，店主、系统管理员、学生和空角色四种拒绝路径才能编译并逐个断言。
        for (List<String> roles : List.<List<String>>of(List.of("STALL_MANAGER"), List.of("SYSTEM_ADMIN"),
                List.of("CUSTOMER"), List.<String>of())) {
            BusinessException exception = assertThrows(BusinessException.class,
                    () -> authority.requireManagerRole(roles));
            assertEquals(com.hbue.ordering.common.core.error.CommonErrorCode.FORBIDDEN,
                    exception.getErrorCode());
        }
        assertThrows(BusinessException.class, () -> authority.requireManagerRole(null));
        verifyNoInteractions(scopeClient, windowClient, redis);
    }

    /**
     * 平台范围解析为不限档口，不调用商品服务展开接口。
     */
    @Test
    void platformScopeResolvesToUnrestrictedWindows() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(true, List.of(), List.of())));

        ReviewAuthorityService.VisibleWindowScope scope = authority.resolveVisibleWindows(9L);

        assertTrue(scope.platform());
        assertTrue(scope.windowIds().isEmpty());
        verifyNoInteractions(windowClient);
    }

    /**
     * 餐厅经理的直接档口与餐厅展开档口合并去重，返回非平台可见集合。
     */
    @Test
    void restaurantScopeMergesDirectAndExpandedWindows() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(false, List.of(2L, 5L), List.of(3L))));
        when(windowClient.getWindowIdsByRestaurants(List.of(3L), "internal-token"))
                .thenReturn(ApiResponse.success(List.of(5L, 6L)));

        ReviewAuthorityService.VisibleWindowScope scope = authority.resolveVisibleWindows(9L);

        assertFalse(scope.platform());
        assertEquals(java.util.Set.of(2L, 5L, 6L), scope.windowIds());
    }

    /**
     * 餐厅展开依赖失败时返回 503 fail-closed，不能降级为空集合。
     */
    @Test
    void restaurantExpansionFailureIsFailClosed() {
        when(redis.getValue(anyString())).thenReturn(null);
        when(scopeClient.getScopes(9L, "internal-token")).thenReturn(ApiResponse.success(
                new CommentUserScopeVO(false, List.of(), List.of(3L))));
        when(windowClient.getWindowIdsByRestaurants(List.of(3L), "internal-token"))
                .thenThrow(new RuntimeException("product-service down"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> authority.resolveVisibleWindows(9L));

        assertEquals(com.hbue.ordering.common.core.error.CommonErrorCode.SERVICE_UNAVAILABLE,
                exception.getErrorCode());
    }
}
