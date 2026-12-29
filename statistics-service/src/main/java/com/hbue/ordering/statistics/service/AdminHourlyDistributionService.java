package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.vo.AdminHourlyDistributionVO;

import java.time.LocalDateTime;

/**
 * 管理端时段分布业务接口。
 *
 * <p>按支付时间所在小时聚合订单数、销售额与份数，并汇总早餐、午餐、晚餐、其他时段
 * 四个餐次；口径与经营报表一致：首次支付归属，退款不冲减。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
public interface AdminHourlyDistributionService {

    /**
     * 查询区间内的时段分布。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；必须落在操作者范围内
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 24 小时与餐次分布
     */
    AdminHourlyDistributionVO distribution(Long operatorId, Long windowId, Long restaurantId,
                                            LocalDateTime from, LocalDateTime to);
}
