package com.hbue.ordering.notification.controller;

import com.hbue.ordering.notification.service.NotificationPreferenceService;
import com.hbue.ordering.notification.service.NotificationService;
import com.hbue.ordering.notification.vo.NotificationPreferenceVO;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 通知偏好接口的角色过滤约定。
 *
 * <p>MERCHANT 只对实际会收到商家待办的店主与餐厅经理展示；学生端、总经理与
 * 系统管理员不应看到这个永远没有内容的开关。过滤必须由服务端统一完成，
 * 不能只依赖某一个客户端隐藏。</p>
 */
class NotificationControllerPreferenceFilterTest {

    @Test
    void shouldHideMerchantPreferenceFromCustomer() {
        var preferenceService = mock(NotificationPreferenceService.class);
        when(preferenceService.list(11L)).thenReturn(List.of(
                new NotificationPreferenceVO("ORDER", "订单状态通知", "订单变化", true),
                new NotificationPreferenceVO("MERCHANT", "商家待办提醒", "新订单", true)
        ));
        var controller = new NotificationController(mock(NotificationService.class), preferenceService);

        var result = controller.preferences(jwt("CUSTOMER")).getData();

        assertEquals(List.of("ORDER"), result.stream().map(NotificationPreferenceVO::category).toList());
    }

    @Test
    void shouldKeepMerchantPreferenceForStoreOwner() {
        var preferenceService = mock(NotificationPreferenceService.class);
        when(preferenceService.list(11L)).thenReturn(List.of(
                new NotificationPreferenceVO("ORDER", "订单状态通知", "订单变化", true),
                new NotificationPreferenceVO("MERCHANT", "商家待办提醒", "新订单", true)
        ));
        var controller = new NotificationController(mock(NotificationService.class), preferenceService);

        var result = controller.preferences(jwt("STALL_MANAGER")).getData();

        assertEquals(2, result.size());
        assertTrue(result.stream().anyMatch(item -> "MERCHANT".equals(item.category())));
    }

    /** 构造只含 subject 与 roles 的最小 JWT，不访问真实认证服务。 */
    private Jwt jwt(String role) {
        return Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("11")
                .claim("roles", List.of(role))
                .build();
    }
}
