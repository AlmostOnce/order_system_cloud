package com.hbue.ordering.statistics.messaging;

import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 销量事件 V4 契约校验与快照映射的单元测试。
 *
 * <p>覆盖 V4 合法校验、渠道与行金额缺失/为负的拒绝、V3 历史事件兼容与快照字段透传；
 * 纯值对象测试，不启动 Spring 容器、不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class SalesPaidEventV4Test {

    /**
     * 支付时间样本。
     */
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 28, 12, 5);

    /**
     * 构造一条 V4 事件，允许按需覆盖渠道与行金额。
     *
     * @param channelCode 渠道编码
     * @param lineAmount  行金额
     * @return 事件实例
     */
    private static SalesPaidEvent v4(String channelCode, BigDecimal lineAmount) {
        return new SalesPaidEvent(4, "order-paid-sales:10086", 10086L, PAID_AT, 3L,
                new BigDecimal("36.00"), channelCode,
                List.of(new SalesPaidEvent.Item(5001L, 12L, "番茄炒蛋", 2, lineAmount)));
    }

    /**
     * 字段完整的 V4 事件合法，且快照映射保留渠道与行金额。
     */
    @Test
    void validV4EventMapsChannelAndLineAmountToSnapshot() {
        SalesPaidEvent event = v4("WECHAT", new BigDecimal("24.00"));

        assertTrue(event.valid());
        OrderPaidSalesSnapshotVO snapshot = event.snapshot();
        assertEquals("WECHAT", snapshot.channelCode());
        assertEquals(1, snapshot.items().size());
        assertEquals(new BigDecimal("24.00"), snapshot.items().get(0).lineAmount());
    }

    /**
     * V4 缺少渠道、渠道超长、行金额缺失或为负都必须判为非法。
     */
    @Test
    void invalidV4EventsAreRejected() {
        assertFalse(v4(null, new BigDecimal("24.00")).valid());
        assertFalse(v4(" ", new BigDecimal("24.00")).valid());
        assertFalse(v4("X".repeat(33), new BigDecimal("24.00")).valid());
        assertFalse(v4("WECHAT", null).valid());
        assertFalse(v4("WECHAT", new BigDecimal("-0.01")).valid());
    }

    /**
     * V3 历史事件允许渠道与行金额为空，且快照字段原样为 null。
     */
    @Test
    void v3LegacyEventAllowsMissingChannelAndLineAmount() {
        SalesPaidEvent event = new SalesPaidEvent(3, "order-paid-sales:10086", 10086L, PAID_AT, 3L,
                new BigDecimal("36.00"),
                List.of(new SalesPaidEvent.Item(5001L, 12L, "番茄炒蛋", 2, null)));

        assertTrue(event.valid());
        assertNull(event.snapshot().channelCode());
        assertNull(event.snapshot().items().get(0).lineAmount());
    }

    /**
     * 旧版构造器仍可用于 V1 事件，且快照字段全为空。
     */
    @Test
    void legacyThreeArgConstructorStillValidForV1() {
        SalesPaidEvent event = new SalesPaidEvent(1, "order-paid-sales:10086", 10086L);

        assertTrue(event.valid());
        assertNull(event.channelCode());
        assertTrue(event.snapshot().items().isEmpty());
    }
}
