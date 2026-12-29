package com.hbue.ordering.statistics.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端时段分布响应。
 *
 * <p>{@code hours} 固定返回 0-23 共 24 项，无成交的小时补零，前端可直接绘制柱状图；
 * {@code mealPeriods} 按早餐、午餐、晚餐、其他时段固定返回四项，由同一份小时聚合结果
 * 在服务端累加得到，避免前端重复计算。金额与份数口径与经营报表一致：按首次支付时间
 * 归属，退款不冲减。</p>
 *
 * @param from        区间起点（含）
 * @param to          区间终点（不含）
 * @param hours       24 个整点的聚合，按小时升序
 * @param mealPeriods 四个餐次时段的聚合，顺序固定为早餐、午餐、晚餐、其他时段
 * @author order-system
 * @date 2026-12-29
 */
public record AdminHourlyDistributionVO(
        LocalDateTime from,
        LocalDateTime to,
        List<HourRow> hours,
        List<MealPeriodRow> mealPeriods
) {
    /**
     * 单个整点的聚合值。
     *
     * @param hour        小时（0-23）
     * @param orderCount  该小时已支付订单数
     * @param grossAmount 该小时应付金额合计
     * @param paidQuantity 该小时菜品原始购买份数
     */
    public record HourRow(int hour, long orderCount, BigDecimal grossAmount, long paidQuantity) {
    }

    /**
     * 单个餐次时段的聚合值。
     *
     * @param code         餐次编码：BREAKFAST/LUNCH/DINNER/OTHER
     * @param label        餐次中文名
     * @param orderCount   该时段已支付订单数
     * @param grossAmount  该时段应付金额合计
     * @param paidQuantity 该时段菜品原始购买份数
     */
    public record MealPeriodRow(String code, String label, long orderCount, BigDecimal grossAmount,
                                long paidQuantity) {
    }
}
