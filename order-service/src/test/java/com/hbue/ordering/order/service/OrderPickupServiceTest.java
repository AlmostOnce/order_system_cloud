package com.hbue.ordering.order.service;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.order.mapper.OrderItemMapper;
import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;
import com.hbue.ordering.order.service.impl.OrderPickupServiceImpl;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class OrderPickupServiceTest {
    private final OrderMapper orders = mock(OrderMapper.class);
    private final OrderItemMapper items = mock(OrderItemMapper.class);
    private final OrderPersistenceService persistence = mock(OrderPersistenceService.class);
    private final DataScopeService scopes = mock(DataScopeService.class);
    private final RedisOperationsService redis = mock(RedisOperationsService.class);
    private final ManagementAuditLogger audit = mock(ManagementAuditLogger.class);
    private final OrderPickupServiceImpl service = new OrderPickupServiceImpl(orders, items, persistence, scopes, redis, audit);
    private final OrderDO order = new OrderDO();

    OrderPickupServiceTest() {
        order.setOrderId(18L);
        order.setOrderNo("ORD123");
        order.setUserId(7L);
        order.setWindowId(2L);
        order.setStatus("待取货");
        order.setVersion(4);
        order.setPickupCode("012345");
        when(orders.selectByActivePickupCode("012345")).thenReturn(order);
        when(orders.selectById(18L)).thenReturn(order);
        when(scopes.canAccessWindow(9L, 2L)).thenReturn(true);
        when(redis.increment("order:pickup:operator-attempts:9", Duration.ofMinutes(1))).thenReturn(1L);
        // 米饭那一份已批准退款，核销时不该交付，总份数只算黄焖鸡的两份。
        when(items.selectByOrderId(18L)).thenReturn(List.of(
                line(101L, "黄焖鸡", 2, 0),
                line(102L, "米饭", 1, 1)));
    }

    @Test
    void onlyOrderOwnerCanRetrieveCode() {
        when(persistence.ensurePickupCode(18L, 7L)).thenReturn("012345");
        assertEquals("012345", service.getOwnPickupCode(7L, 18L));
        assertThrows(BusinessException.class, () -> service.getOwnPickupCode(9L, 18L));
        verify(persistence, never()).ensurePickupCode(18L, 9L);
    }

    @Test
    void correctCodeCompletesOnlyScopedWaitingOrder() {
        when(persistence.completeWithPickupCode(18L, 4, "012345")).thenReturn(true);
        assertEquals("已完成", service.verifyPickup(9L, "012345").getStatus());
        verify(persistence).completeWithPickupCode(18L, 4, "012345");
    }

    /**
     * 核销成功要能当场核对交付内容：返回订单号、明细与可交付总份数。
     *
     * <p>已批准退款的份数不再交付，总份数按可履约份数汇总，因此米饭那一份不计入。</p>
     */
    @Test
    void verifiedPickupReturnsDeliveryLines() {
        when(persistence.completeWithPickupCode(18L, 4, "012345")).thenReturn(true);

        var result = service.verifyPickup(9L, "012345");

        assertEquals(18L, result.getOrderId());
        assertEquals("ORD123", result.getOrderNo());
        assertEquals("已完成", result.getStatus());
        assertEquals(2, result.getItems().size());
        assertEquals("黄焖鸡", result.getItems().getFirst().getProductName());
        assertEquals(2, result.getItems().getFirst().getQuantity());
        assertEquals(2, result.getTotalQuantity());
        verify(items).selectByOrderId(18L);
    }

    /**
     * 明细缺失只影响展示，不能把已经完成的核销变成失败。
     */
    @Test
    void verifiedPickupWithoutLinesStillSucceeds() {
        when(persistence.completeWithPickupCode(18L, 4, "012345")).thenReturn(true);
        when(items.selectByOrderId(18L)).thenReturn(List.of());

        var result = service.verifyPickup(9L, "012345");

        assertEquals("已完成", result.getStatus());
        assertEquals(0, result.getTotalQuantity());
        assertTrue(result.getItems().isEmpty());
    }

    @Test
    void wrongCodeNeverChangesOrder() {
        assertThrows(BusinessException.class, () -> service.verifyPickup(9L, "999999"));
        verifyNoInteractions(persistence);
        // 失败响应不得携带任何订单内容，因此也不能去查明细。
        verifyNoInteractions(items);
    }

    @Test
    void outOfScopeCannotVerifyButStillConsumesAttemptBudget() {
        when(scopes.canAccessWindow(9L, 2L)).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.verifyPickup(9L, "012345"));
        verifyNoInteractions(persistence);
        verifyNoInteractions(items);
        verify(redis).increment("order:pickup:operator-attempts:9", Duration.ofMinutes(1));
    }

    @Test
    void preparingAndCompletedOrdersCannotBeVerified() {
        order.setStatus("制作中");
        assertThrows(BusinessException.class, () -> service.verifyPickup(9L, "012345"));
        order.setStatus("已完成");
        assertThrows(BusinessException.class, () -> service.verifyPickup(9L, "012345"));
        verifyNoInteractions(persistence);
        verify(redis, times(2)).increment("order:pickup:operator-attempts:9", Duration.ofMinutes(1));
    }

    @Test
    void rateLimitAndConcurrentUpdateAreRejected() {
        when(redis.increment(anyString(), any(Duration.class))).thenReturn(31L);
        assertThrows(BusinessException.class, () -> service.verifyPickup(9L, "012345"));
        verifyNoInteractions(persistence);
        when(redis.increment(anyString(), any(Duration.class))).thenReturn(1L);
        when(persistence.completeWithPickupCode(18L, 4, "012345")).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.verifyPickup(9L, "012345"));
    }

    /**
     * 构造一行订单明细快照，只填核销展示与可履约份数计算所需的字段。
     *
     * @param itemId           明细主键
     * @param productName      下单时的菜品名称
     * @param quantity         下单份数
     * @param approvedQuantity 已批准退款的份数
     * @return 订单明细持久化对象
     */
    private OrderItemDO line(long itemId, String productName, int quantity, int approvedQuantity) {
        OrderItemDO item = new OrderItemDO();
        item.setItemId(itemId);
        item.setOrderId(18L);
        item.setProductNameSnapshot(productName);
        item.setSpecificationTextSnapshot("");
        item.setQuantity(quantity);
        item.setRefundApprovedQuantity(approvedQuantity);
        item.setRefundedQuantity(0);
        item.setLineAmount(java.math.BigDecimal.ZERO);
        return item;
    }
}
