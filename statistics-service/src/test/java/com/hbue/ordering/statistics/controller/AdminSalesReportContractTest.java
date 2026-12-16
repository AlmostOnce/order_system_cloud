package com.hbue.ordering.statistics.controller;

import org.junit.jupiter.api.Test;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 经营报表接口契约测试。
 *
 * <p>角色表达式、参数名与日期格式是前后端联调的稳定契约。经营报表接口已从
 * order-service 迁移到本服务（2026-12-11 统计拆分），契约测试随接口同步搬家，
 * 这里用反射直接断言注解，不启动 Spring 容器，也不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-16
 */
class AdminSalesReportContractTest {

    /**
     * 经营报表允许三种业务角色，系统管理员不参与。
     */
    @Test
    void shouldAllowThreeBusinessRolesForReport() throws NoSuchMethodException {
        assertEquals(
                "hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')",
                AdminSalesReportController.class
                        .getMethod("salesReport", Jwt.class, Long.class, Long.class,
                                String.class, String.class,
                                LocalDateTime.class, LocalDateTime.class)
                        .getAnnotation(PreAuthorize.class)
                        .value()
        );
    }

    /**
     * 报表时间参数必须是 ISO 日期时间，避免不同时区格式混用。
     *
     * <p>与旧契约的差异：from/to 在统计拆分后改为必填（订单服务时代可选），
     * 并新增 restaurantId 与 bucket/compare 两个口径参数。</p>
     */
    @Test
    void shouldDeclareIsoDateTimeForReportRange() throws NoSuchMethodException {
        var parameters = AdminSalesReportController.class
                .getMethod("salesReport", Jwt.class, Long.class, Long.class,
                        String.class, String.class,
                        LocalDateTime.class, LocalDateTime.class)
                .getParameters();
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[1].getAnnotation(RequestParam.class).required());
        assertEquals("restaurantId", parameters[2].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[2].getAnnotation(RequestParam.class).required());
        assertEquals("from", parameters[5].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[5].getAnnotation(RequestParam.class).required());
        assertEquals("to", parameters[6].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[6].getAnnotation(RequestParam.class).required());
        assertEquals(DateTimeFormat.ISO.DATE_TIME,
                parameters[5].getAnnotation(DateTimeFormat.class).iso());
        assertEquals(DateTimeFormat.ISO.DATE_TIME,
                parameters[6].getAnnotation(DateTimeFormat.class).iso());
    }
}
