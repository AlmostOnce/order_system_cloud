package com.hbue.ordering.product.controller;

import com.hbue.ordering.common.web.audit.Audited;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 管理端库存接口权限与审计约定测试。
 *
 * <p>库存只读允许店主与食堂经理，调整仅店主且必须记录 STOCK_ADJUST 审计；
 * 服务端数据范围与菜品归属校验由 ProductStockAdminService 负责。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class ProductStockAdministrationControllerTest {

    @Test
    void shouldRestrictReadAndAdjustRoles() throws Exception {
        Method list = ProductStockAdministrationController.class.getMethod(
                "listWindowStocks",
                org.springframework.security.oauth2.jwt.Jwt.class,
                Long.class
        );
        PreAuthorize listAuth = list.getAnnotation(PreAuthorize.class);
        assertNotNull(listAuth);
        assertEquals("hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')", listAuth.value());

        Method adjust = ProductStockAdministrationController.class.getMethod(
                "adjustStock",
                org.springframework.security.oauth2.jwt.Jwt.class,
                Long.class,
                Long.class,
                com.hbue.ordering.product.dto.request.ProductStockAdjustRequest.class
        );
        PreAuthorize adjustAuth = adjust.getAnnotation(PreAuthorize.class);
        assertNotNull(adjustAuth);
        assertEquals("hasRole('STALL_MANAGER')", adjustAuth.value());
        Audited audited = adjust.getAnnotation(Audited.class);
        assertNotNull(audited);
        assertEquals("STOCK_ADJUST", audited.action());
        assertEquals("PRODUCT", audited.targetType());
        assertEquals("#productId", audited.targetId());
    }
}
