package com.hbue.ordering.statistics.controller;

import org.junit.jupiter.api.Test;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Method;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理端新增统计端点的契约测试。
 *
 * <p>角色表达式、参数名、必填性与 ISO 日期时间格式是前后端联调的稳定契约；
 * 这里用反射直接断言注解，不启动 Spring 容器、不连接数据库，也不运行 Maven 之外的构建。
 * 覆盖经营报表的概览与导出、菜品排行（含 P2 排序口径）、时段分布与支付渠道分布五个入口。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
class AdminAnalyticsContractTest {

    /**
     * 新增端点沿用经营报表的三种业务角色，系统管理员不参与。
     */
    @Test
    void shouldAllowThreeBusinessRolesForNewEndpoints() throws NoSuchMethodException {
        String expected = "hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER','GENERAL_MANAGER')";
        Method overview = AdminSalesReportController.class.getMethod("overview", Jwt.class, Long.class, Long.class,
                String.class, String.class, int.class, LocalDateTime.class, LocalDateTime.class);
        Method export = AdminSalesReportController.class.getMethod("exportSalesReport", Jwt.class, Long.class,
                Long.class, String.class, String.class, LocalDateTime.class, LocalDateTime.class);
        Method ranking = AdminProductRankingController.class.getMethod("productRanking", Jwt.class, Long.class,
                Long.class, int.class, String.class, LocalDateTime.class, LocalDateTime.class);
        Method hourly = AdminHourlyDistributionController.class.getMethod("hourlyDistribution", Jwt.class, Long.class,
                Long.class, LocalDateTime.class, LocalDateTime.class);
        Method channel = AdminChannelDistributionController.class.getMethod("channelDistribution", Jwt.class,
                Long.class, Long.class, LocalDateTime.class, LocalDateTime.class);
        assertEquals(expected, overview.getAnnotation(PreAuthorize.class).value());
        assertEquals(expected, export.getAnnotation(PreAuthorize.class).value());
        assertEquals(expected, ranking.getAnnotation(PreAuthorize.class).value());
        assertEquals(expected, hourly.getAnnotation(PreAuthorize.class).value());
        assertEquals(expected, channel.getAnnotation(PreAuthorize.class).value());
    }

    /**
     * 概览端点：windowId/restaurantId/bucket/compare 可选，topLimit 默认 8，from/to 必填且为 ISO 时间。
     */
    @Test
    void shouldDeclareOverviewParameters() throws NoSuchMethodException {
        var parameters = AdminSalesReportController.class.getMethod("overview", Jwt.class, Long.class, Long.class,
                String.class, String.class, int.class, LocalDateTime.class, LocalDateTime.class).getParameters();
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[1].getAnnotation(RequestParam.class).required());
        assertEquals("restaurantId", parameters[2].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[2].getAnnotation(RequestParam.class).required());
        assertEquals("bucket", parameters[3].getAnnotation(RequestParam.class).name());
        assertEquals("DAY", parameters[3].getAnnotation(RequestParam.class).defaultValue());
        assertEquals("compare", parameters[4].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[4].getAnnotation(RequestParam.class).required());
        assertEquals("topLimit", parameters[5].getAnnotation(RequestParam.class).name());
        assertEquals("8", parameters[5].getAnnotation(RequestParam.class).defaultValue());
        assertEquals("from", parameters[6].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[6].getAnnotation(RequestParam.class).required());
        assertEquals("to", parameters[7].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[7].getAnnotation(RequestParam.class).required());
        assertEquals(DateTimeFormat.ISO.DATE_TIME, parameters[6].getAnnotation(DateTimeFormat.class).iso());
        assertEquals(DateTimeFormat.ISO.DATE_TIME, parameters[7].getAnnotation(DateTimeFormat.class).iso());
    }

    /**
     * 导出端点与经营报表参数一致，不新增客户端可控的文件名参数。
     */
    @Test
    void shouldDeclareExportParameters() throws NoSuchMethodException {
        var parameters = AdminSalesReportController.class.getMethod("exportSalesReport", Jwt.class, Long.class,
                Long.class, String.class, String.class, LocalDateTime.class, LocalDateTime.class).getParameters();
        assertEquals(7, parameters.length);
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertEquals("restaurantId", parameters[2].getAnnotation(RequestParam.class).name());
        assertEquals("bucket", parameters[3].getAnnotation(RequestParam.class).name());
        assertEquals("DAY", parameters[3].getAnnotation(RequestParam.class).defaultValue());
        assertEquals("compare", parameters[4].getAnnotation(RequestParam.class).name());
        assertEquals("from", parameters[5].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[5].getAnnotation(RequestParam.class).required());
        assertEquals("to", parameters[6].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[6].getAnnotation(RequestParam.class).required());
    }

    /**
     * 菜品排行端点：limit 默认 20，sort 默认 quantity（P2 新增排序口径），from/to 必填且为 ISO 时间。
     */
    @Test
    void shouldDeclareProductRankingParameters() throws NoSuchMethodException {
        var parameters = AdminProductRankingController.class.getMethod("productRanking", Jwt.class, Long.class,
                Long.class, int.class, String.class, LocalDateTime.class, LocalDateTime.class).getParameters();
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[1].getAnnotation(RequestParam.class).required());
        assertEquals("restaurantId", parameters[2].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[2].getAnnotation(RequestParam.class).required());
        assertEquals("limit", parameters[3].getAnnotation(RequestParam.class).name());
        assertEquals("20", parameters[3].getAnnotation(RequestParam.class).defaultValue());
        assertEquals("sort", parameters[4].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[4].getAnnotation(RequestParam.class).required());
        assertEquals("quantity", parameters[4].getAnnotation(RequestParam.class).defaultValue());
        assertEquals("from", parameters[5].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[5].getAnnotation(RequestParam.class).required());
        assertEquals("to", parameters[6].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[6].getAnnotation(RequestParam.class).required());
        assertEquals(DateTimeFormat.ISO.DATE_TIME, parameters[5].getAnnotation(DateTimeFormat.class).iso());
        assertEquals(DateTimeFormat.ISO.DATE_TIME, parameters[6].getAnnotation(DateTimeFormat.class).iso());
    }

    /**
     * 支付渠道分布端点：只接收范围与时间参数，不暴露任何客户端粒度或渠道参数。
     */
    @Test
    void shouldDeclareChannelDistributionParameters() throws NoSuchMethodException {
        var parameters = AdminChannelDistributionController.class.getMethod("channelDistribution", Jwt.class,
                Long.class, Long.class, LocalDateTime.class, LocalDateTime.class).getParameters();
        assertEquals(5, parameters.length);
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[1].getAnnotation(RequestParam.class).required());
        assertEquals("restaurantId", parameters[2].getAnnotation(RequestParam.class).name());
        assertFalse(parameters[2].getAnnotation(RequestParam.class).required());
        assertEquals("from", parameters[3].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[3].getAnnotation(RequestParam.class).required());
        assertEquals("to", parameters[4].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[4].getAnnotation(RequestParam.class).required());
        assertEquals(DateTimeFormat.ISO.DATE_TIME, parameters[3].getAnnotation(DateTimeFormat.class).iso());
        assertEquals(DateTimeFormat.ISO.DATE_TIME, parameters[4].getAnnotation(DateTimeFormat.class).iso());
    }

    /**
     * 时段分布端点：只接收范围与时间参数，不暴露任何客户端粒度或分桶参数。
     */
    @Test
    void shouldDeclareHourlyDistributionParameters() throws NoSuchMethodException {
        var parameters = AdminHourlyDistributionController.class.getMethod("hourlyDistribution", Jwt.class, Long.class,
                Long.class, LocalDateTime.class, LocalDateTime.class).getParameters();
        assertEquals(5, parameters.length);
        assertEquals("windowId", parameters[1].getAnnotation(RequestParam.class).name());
        assertEquals("restaurantId", parameters[2].getAnnotation(RequestParam.class).name());
        assertEquals("from", parameters[3].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[3].getAnnotation(RequestParam.class).required());
        assertEquals("to", parameters[4].getAnnotation(RequestParam.class).name());
        assertTrue(parameters[4].getAnnotation(RequestParam.class).required());
    }
}
