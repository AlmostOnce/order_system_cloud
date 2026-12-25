package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiOrderReadClient;
import com.hbue.ordering.ai.client.dto.AiOrderItemView;
import com.hbue.ordering.ai.client.dto.AiOrderPageView;
import com.hbue.ordering.ai.client.dto.AiOrderSummaryView;
import com.hbue.ordering.ai.config.AiUserProfileProperties;
import com.hbue.ordering.ai.mapper.AiUserProfileMapper;
import com.hbue.ordering.ai.model.AiUserProfileDO;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.BadSqlGrammarException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 用户画像摘要派生与降级逻辑单元测试。
 *
 * <p>重点验证：只取实选规格映射口味（不把商品可选全集当口味、不出现编码标签）、
 * 排除取消/退款/超期订单与已退款份数、冷启动不落空行但用负缓存、TTL 内直接读快照表、
 * V20 表尚未创建时降级到内存缓存且不抛异常、下游订单服务故障时静默返回空串。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiUserProfileServiceImplTest {

    private AiUserProfileMapper mapper;
    private AiOrderReadClient orderClient;
    private AiUserProfileProperties properties;
    private AiUserProfileServiceImpl service;

    @BeforeEach
    void setUp() {
        mapper = mock(AiUserProfileMapper.class);
        orderClient = mock(AiOrderReadClient.class);
        properties = new AiUserProfileProperties();
        properties.setEmptyCacheMinutes(30);
        properties.validate();
        service = new AiUserProfileServiceImpl(mapper, orderClient, properties);
    }

    /** 有效订单派生：窗口名、实选规格口味中文标签与价格带正确入摘要，且不含订单号或编码。 */
    @Test
    void shouldDeriveProfileFromRealOrdersAndPersistSnapshot() {
        List<AiOrderSummaryView> orders = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            orders.add(order(1000L + i, "已支付", 2L, "一食堂二楼粉面", "15.50",
                    "辣度：微辣；甜度：少糖", LocalDateTime.now().minusDays(i + 1)));
        }
        // 混入一条已取消订单（窗口名不同，绝不能计入窗口偏好）。
        orders.add(order(2000L, "已取消", 9L, "已取消专属窗口", "88.00", "辣度：特辣",
                LocalDateTime.now().minusDays(1)));
        when(orderClient.listMyOrders(eq("Bearer t"), eq("all"), any(), anyInt()))
                .thenReturn(ApiResponse.success(new AiOrderPageView(orders, null, false)));

        String summary = service.resolveProfileSummary(42L, "Bearer t");

        assertNotNull(summary);
        assertTrue(summary.contains("一食堂二楼粉面"), summary);
        assertTrue(summary.contains("微辣") && summary.contains("少糖"), summary);
        assertFalse(summary.contains("特辣"), "已取消订单的特辣不应计入画像: " + summary);
        assertFalse(summary.contains("已取消专属窗口"), summary);
        assertTrue(summary.contains("10–20元"), summary);
        assertFalse(summary.contains("1000"), "摘要不能包含订单号");
        assertFalse(summary.contains("SPICE"), "摘要不能包含内部标签编码");
        assertTrue(summary.length() <= 120, summary);

        ArgumentCaptor<AiUserProfileDO> captor = ArgumentCaptor.forClass(AiUserProfileDO.class);
        verify(mapper).upsert(captor.capture());
        assertEquals(42L, captor.getValue().getUserId());
        assertEquals("2", captor.getValue().getFavoriteWindowIds());
        assertNotNull(captor.getValue().getExpiresAt());
        assertTrue(captor.getValue().getExpiresAt().isAfter(LocalDateTime.now().plusDays(6)));
        assertEquals("", captor.getValue().getAvoidTags());

        // 第二次调用命中刚落库的未过期快照（模拟 DB 回查返回该行），不再请求订单服务。
        AiUserProfileDO persisted = captor.getValue();
        persisted.setExpiresAt(LocalDateTime.now().plusDays(7));
        when(mapper.selectByUserId(42L)).thenReturn(persisted);
        assertEquals(summary, service.resolveProfileSummary(42L, "Bearer t"));
        verify(orderClient, times(1)).listMyOrders(anyString(), anyString(), any(), anyInt());
    }

    /** 冷启动有效订单不足 minOrders 时不写画像行、返回空串，并用内存负缓存避免重复拉订单。 */
    @Test
    void shouldSkipColdStartAndUseNegativeCache() {
        List<AiOrderSummaryView> orders = List.of(
                order(1L, "已支付", 1L, "窗口A", "12", "辣度：微辣", LocalDateTime.now().minusDays(1)));
        when(orderClient.listMyOrders(anyString(), anyString(), any(), anyInt()))
                .thenReturn(ApiResponse.success(new AiOrderPageView(orders, null, false)));

        assertEquals("", service.resolveProfileSummary(7L, "Bearer t"));
        assertEquals("", service.resolveProfileSummary(7L, "Bearer t"));
        verify(orderClient, times(1)).listMyOrders(anyString(), anyString(), any(), anyInt());
        verify(mapper, never()).upsert(any());
    }

    /** 全部退款的份数不计入口味权重，超过 90 天回溯窗口的旧订单也被排除。 */
    @Test
    void shouldExcludeRefundedQuantityAndOldOrders() {
        List<AiOrderSummaryView> orders = new ArrayList<>();
        // 3 笔含「特辣」但全退完的明细，不应该贡献特辣口味。
        for (int i = 0; i < 3; i++) {
            orders.add(orderWithRefundedItem(3000L + i, 2, 2, "辣度：特辣"));
        }
        // 3 笔近 91 天的旧订单也不计入。
        for (int i = 0; i < 3; i++) {
            orders.add(order(4000L + i, "已完成", 1L, "老窗口", "15", "辣度：特辣",
                    LocalDateTime.now().minusDays(91 + i)));
        }
        // 3 笔真正有效的「不辣」订单。
        for (int i = 0; i < 3; i++) {
            orders.add(order(5000L + i, "已完成", 3L, "粥铺窗口", "11", "辣度：不辣",
                    LocalDateTime.now().minusDays(i)));
        }
        when(orderClient.listMyOrders(anyString(), anyString(), any(), anyInt()))
                .thenReturn(ApiResponse.success(new AiOrderPageView(orders, null, false)));

        String summary = service.resolveProfileSummary(8L, "Bearer t");
        assertTrue(summary.contains("粥铺窗口"), summary);
        assertTrue(summary.contains("不辣"), summary);
        assertFalse(summary.contains("特辣"), summary);
    }

    /** 画像表尚未执行 V20 建表（SQL 语法/表不存在异常）时：读异常不阻断派生，写异常落内存短缓存。 */
    @Test
    void shouldDegradeGracefullyWhenProfileTableMissing() {
        when(mapper.selectByUserId(anyLong())).thenThrow(new BadSqlGrammarException("select", "sql",
                new java.sql.SQLSyntaxErrorException("Table 'ai_db.ai_user_profile' doesn't exist")));
        org.mockito.Mockito.doThrow(new BadSqlGrammarException("insert", "sql",
                new java.sql.SQLSyntaxErrorException("Table 'ai_db.ai_user_profile' doesn't exist")))
                .when(mapper).upsert(any());
        List<AiOrderSummaryView> orders = List.of(
                order(1L, "已支付", 5L, "二食堂麻辣烫", "18", "辣度：中辣", LocalDateTime.now().minusDays(1)),
                order(2L, "已支付", 5L, "二食堂麻辣烫", "19", "辣度：中辣", LocalDateTime.now().minusDays(2)),
                order(3L, "已支付", 5L, "二食堂麻辣烫", "17", "辣度：中辣", LocalDateTime.now().minusDays(3)));
        when(orderClient.listMyOrders(anyString(), anyString(), any(), anyInt()))
                .thenReturn(ApiResponse.success(new AiOrderPageView(orders, null, false)));

        String first = service.resolveProfileSummary(9L, "Bearer t");
        String second = service.resolveProfileSummary(9L, "Bearer t");
        assertEquals(first, second);
        assertTrue(first.contains("二食堂麻辣烫"), first);
        verify(orderClient, times(1)).listMyOrders(anyString(), anyString(), any(), anyInt());
    }

    /** 过期画像即使 summary 非空也不入模，必须触发重算；订单服务 503 时降级返回空串。 */
    @Test
    void expiredProfileMustNotBeUsedAndOrderOutageReturnsEmpty() {
        AiUserProfileDO expired = new AiUserProfileDO();
        expired.setUserId(10L);
        expired.setProfileSummary("旧画像：常点某窗口");
        expired.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(mapper.selectByUserId(10L)).thenReturn(expired);
        FeignException feignDown = mock(FeignException.class);
        when(feignDown.status()).thenReturn(503);
        when(orderClient.listMyOrders(anyString(), anyString(), any(), anyInt())).thenThrow(feignDown);

        assertEquals("", service.resolveProfileSummary(10L, "Bearer t"));
        verify(mapper, never()).upsert(any());
    }

    /**
     * 列表接口不返回菜品明细（items 为 null）时，按受控次数回查订单详情读取实选规格口味；
     * 详情失败只跳过该单口味，不影响窗口与价格带统计。
     */
    @Test
    void shouldFetchOrderDetailWhenListItemsMissing() {
        List<AiOrderSummaryView> orders = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            long orderId = 6000L + i;
            orders.add(new AiOrderSummaryView(orderId, "ORD" + orderId, 4L, "麻辣烫窗口",
                    new BigDecimal("18.00"), new BigDecimal("18.00"), "已支付",
                    LocalDateTime.now().minusDays(i + 1).toString(), null));
            AiOrderSummaryView detail = new AiOrderSummaryView(orderId, "ORD" + orderId, 4L, "麻辣烫窗口",
                    new BigDecimal("18.00"), new BigDecimal("18.00"), "已支付",
                    LocalDateTime.now().minusDays(i + 1).toString(),
                    List.of(new AiOrderItemView(88L, "麻辣烫", 1, new BigDecimal("18.00"), "辣度：中辣", 0)));
            when(orderClient.getMyOrderDetail("Bearer t", orderId)).thenReturn(ApiResponse.success(detail));
        }
        when(orderClient.listMyOrders(eq("Bearer t"), eq("all"), any(), anyInt()))
                .thenReturn(ApiResponse.success(new AiOrderPageView(orders, null, false)));

        String summary = service.resolveProfileSummary(12L, "Bearer t");

        assertTrue(summary.contains("麻辣烫窗口"), summary);
        assertTrue(summary.contains("中辣"), summary);
        verify(orderClient, times(3)).getMyOrderDetail(eq("Bearer t"), anyLong());
    }

    /** 删除画像透传到 Mapper，非法 userId 不执行删除。 */
    @Test
    void shouldDeleteProfileByUser() {
        service.deleteProfile(55L);
        verify(mapper).deleteByUserId(55L);
        service.deleteProfile(0L);
        verify(mapper, times(1)).deleteByUserId(anyLong());
    }

    private AiOrderSummaryView order(long id, String status, long windowId, String windowName,
                                     String payable, String specText, LocalDateTime createdAt) {
        AiOrderItemView item = new AiOrderItemView(88L, "测试菜品", 1, new BigDecimal("15.00"), specText, 0);
        return new AiOrderSummaryView(id, "ORD20261224" + id, windowId, windowName, new BigDecimal(payable),
                new BigDecimal(payable), status, createdAt.toString(), List.of(item));
    }

    private AiOrderSummaryView orderWithRefundedItem(long id, int qty, int refunded, String specText) {
        AiOrderItemView item = new AiOrderItemView(88L, "测试菜品", qty, new BigDecimal("15.00"), specText, refunded);
        return new AiOrderSummaryView(id, "ORD" + id, 7L, "退款窗口", new BigDecimal("30"), new BigDecimal("30"), "已完成",
                LocalDateTime.now().minusDays(1).toString(), List.of(item));
    }
}
