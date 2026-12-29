package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.RefundProjectionMapper;
import com.hbue.ordering.statistics.messaging.RefundedEvent;
import com.hbue.ordering.statistics.model.RefundEventDO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 退款事件投影幂等逻辑的单元测试。
 *
 * <p>覆盖首次落库、重复消息逐字段一致吸收、金额标度差异容忍、不一致拒绝与非法事件拒绝；
 * 不启动 Spring 容器、不连接数据库，按项目约定不运行 Maven。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class RefundProjectionServiceImplTest {

    /**
     * 退款事实 Mapper 替身。
     */
    private final RefundProjectionMapper mapper = mock(RefundProjectionMapper.class);

    /**
     * 被测投影服务；报表缓存以替身注入，只验证失效调用不阻断幂等逻辑。
     */
    private final RefundProjectionServiceImpl service =
            new RefundProjectionServiceImpl(mapper, mock(AdminReportCacheService.class));

    /**
     * 构造一条字段完整的合法退款事件。
     *
     * @param amount 退款金额
     * @return 合法事件
     */
    private static RefundedEvent event(String amount) {
        return new RefundedEvent(1, "order-refunded:901", 901L, 10086L, 3L, 12L, "番茄炒蛋", 1,
                new BigDecimal(amount), LocalDateTime.of(2026, 12, 28, 12, 30));
    }

    /**
     * 构造与事件字段一致的已存行，金额使用不同标度验证数值比较。
     *
     * @return 已存事实行
     */
    private static RefundEventDO stored() {
        RefundEventDO row = new RefundEventDO();
        row.setRefundId(901L);
        row.setEventId("order-refunded:901");
        row.setOrderId(10086L);
        row.setWindowId(3L);
        row.setProductId(12L);
        row.setProductName("番茄炒蛋");
        row.setQuantity(1);
        row.setAmount(new BigDecimal("12.0"));
        row.setRefundedAt(LocalDateTime.of(2026, 12, 28, 12, 30));
        row.setEventVersion(1);
        return row;
    }

    /**
     * 首次消费直接落库，不触发冲突读取。
     */
    @Test
    void firstDeliveryIsInserted() {
        when(mapper.insertIfAbsent(any(RefundEventDO.class))).thenReturn(1);

        assertDoesNotThrow(() -> service.record(event("12.00")));

        verify(mapper).insertIfAbsent(any(RefundEventDO.class));
        verify(mapper, never()).selectByRefundId(any());
    }

    /**
     * 重复消息逐字段一致时幂等吸收，金额 12.00 与 12.0 视为同一事实。
     */
    @Test
    void duplicateWithSameFactsIsAbsorbed() {
        when(mapper.insertIfAbsent(any(RefundEventDO.class))).thenReturn(0);
        when(mapper.selectByRefundId(901L)).thenReturn(stored());

        assertDoesNotThrow(() -> service.record(event("12.00")));
    }

    /**
     * 同一退款单金额不一致时拒绝确认，交由 Broker 重投与死信排查。
     */
    @Test
    void duplicateWithDifferentAmountIsRejected() {
        when(mapper.insertIfAbsent(any(RefundEventDO.class))).thenReturn(0);
        when(mapper.selectByRefundId(901L)).thenReturn(stored());

        assertThrows(IllegalStateException.class, () -> service.record(event("13.00")));
    }

    /**
     * 冲突后读不到既有行属于异常状态，拒绝确认而不是当作成功。
     */
    @Test
    void conflictWithoutStoredRowIsRejected() {
        when(mapper.insertIfAbsent(any(RefundEventDO.class))).thenReturn(0);
        when(mapper.selectByRefundId(901L)).thenReturn(null);

        assertThrows(IllegalStateException.class, () -> service.record(event("12.00")));
    }

    /**
     * 事件键与退款单不匹配或金额为负属于非法消息，直接拒绝且不写库。
     */
    @Test
    void invalidEventIsRejectedBeforeWrite() {
        RefundedEvent wrongKey = new RefundedEvent(1, "order-refunded:999", 901L, 10086L, 3L, 12L,
                "番茄炒蛋", 1, new BigDecimal("12.00"), LocalDateTime.of(2026, 12, 28, 12, 30));
        RefundedEvent negative = new RefundedEvent(1, "order-refunded:901", 901L, 10086L, 3L, 12L,
                "番茄炒蛋", 1, new BigDecimal("-1.00"), LocalDateTime.of(2026, 12, 28, 12, 30));

        assertThrows(IllegalArgumentException.class, () -> service.record(wrongKey));
        assertThrows(IllegalArgumentException.class, () -> service.record(negative));
        verify(mapper, never()).insertIfAbsent(any());
    }
}
