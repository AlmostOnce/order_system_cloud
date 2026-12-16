package com.hbue.ordering.order.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.RequestParam;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 订单队列接口契约测试。
 *
 * <p>角色表达式与参数名是前后端联调的稳定契约。这里用反射直接断言注解，
 * 不启动 Spring 容器，也不连接数据库。</p>
 *
 * <p>经营报表契约测试已随接口迁移至 statistics-service 的
 * {@code AdminSalesReportContractTest}，本类不再覆盖报表端点。</p>
 *
 * @author order-system
 * @date 2026-11-28
 */
class OrderAdminContractTest {

    /**
     * 订单队列只允许档口负责人与餐厅经理访问。
     */
    @Test
    void shouldRestrictQueueToBusinessRoles() throws NoSuchMethodException {
        assertEquals(
                "hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')",
                OrderController.class
                        .getMethod("windowQueue", Jwt.class, Long.class, String.class,
                                String.class, int.class)
                        .getAnnotation(PreAuthorize.class)
                        .value()
        );
    }

    /**
     * 队列参数名必须显式声明，windowId 不能省略。
     */
    @Test
    void shouldDeclareQueueParameterNames() throws NoSuchMethodException {
        var parameters = OrderController.class
                .getMethod("windowQueue", Jwt.class, Long.class, String.class,
                        String.class, int.class)
                .getParameters();
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[1].getAnnotation(RequestParam.class).required());
        assertEquals("status", parameters[2].getAnnotation(RequestParam.class).name());
        assertEquals("all", parameters[2].getAnnotation(RequestParam.class).defaultValue());
        assertEquals("cursor", parameters[3].getAnnotation(RequestParam.class).name());
        assertEquals("limit", parameters[4].getAnnotation(RequestParam.class).name());
    }
}
