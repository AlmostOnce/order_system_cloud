package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;

/**
 * 经营统计趋势中的一个时间点。
 *
 * <p>{@code period} 的格式由请求粒度决定：日粒度形如 {@code 2026-11-30}，
 * ISO 周粒度形如 {@code 2026-W49}，月粒度形如 {@code 2026-11}。前端只负责展示，
 * 不重新聚合金额。</p>
 *
 * @param period       时间粒度标签
 * @param grossAmount  该时间点内应付金额合计
 * @param orderCount   该时间点内已支付订单数
 * @param paidQuantity 该时间点内菜品原始购买份数；退款不冲减
 * @author order-system
 * @date 2026-11-30
 */
public record SalesTrendPointVO(String period, BigDecimal grossAmount, long orderCount, long paidQuantity) {
}
