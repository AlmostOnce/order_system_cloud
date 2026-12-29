package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端支付渠道分布响应。
 *
 * <p>按订单首次支付成功时的渠道编码聚合区间内的已支付订单数、销售额与份数，
 * 无渠道或渠道为空的历史记录统一归入 {@code UNKNOWN}。{@code share} 为该渠道销售额
 * 占区间总销售额的百分比（服务端保留两位小数，总销售额为 0 时为 0.00）。金额口径与
 * 经营报表一致：首次支付归属，退款不冲减。</p>
 *
 * @param from             区间起点（含）
 * @param to               区间终点（不含）
 * @param windowId         请求指定的单档口；按范围汇总时为 null
 * @param channels         各渠道聚合行，按销售额降序、渠道编码升序
 * @param totalOrderCount  区间内已支付订单总数（各渠道之和）
 * @param totalGrossAmount 区间内应付金额合计（各渠道之和）
 * @author order-system
 * @date 2026-12-30
 */
public record AdminChannelDistributionVO(
        LocalDateTime from,
        LocalDateTime to,
        Long windowId,
        List<ChannelRow> channels,
        long totalOrderCount,
        BigDecimal totalGrossAmount
) {
    /**
     * 单个支付渠道的聚合行。
     *
     * @param channelCode  渠道编码；无渠道记录为 UNKNOWN
     * @param orderCount   该渠道区间内已支付订单数
     * @param grossAmount  该渠道区间内应付金额合计
     * @param paidQuantity 该渠道区间内菜品原始购买份数
     * @param share        该渠道销售额占区间总销售额的百分比，两位小数
     */
    public record ChannelRow(
            String channelCode,
            long orderCount,
            BigDecimal grossAmount,
            long paidQuantity,
            BigDecimal share
    ) {
    }
}
