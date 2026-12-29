package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.vo.AdminChannelDistributionVO;

import java.time.LocalDateTime;

/**
 * 管理端支付渠道分布业务接口。
 *
 * <p>只统计区间内已支付订单的渠道分布，与经营报表共用数据范围解析、区间上限与 fail-closed 规则；
 * 无渠道记录归入 UNKNOWN，不猜测渠道。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public interface AdminChannelDistributionService {

    /**
     * 查询区间内支付渠道分布。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；必须落在操作者范围内
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 渠道分布
     */
    AdminChannelDistributionVO distribution(Long operatorId, Long windowId, Long restaurantId,
                                            LocalDateTime from, LocalDateTime to);
}
