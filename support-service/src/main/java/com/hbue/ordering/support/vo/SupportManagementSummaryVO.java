package com.hbue.ordering.support.vo;

/**
 * 管理端工单待办计数。
 *
 * <p>用于工作台与工单队列页的概览卡：一次聚合返回各状态数量，避免前端逐页
 * 拉取队列后本地统计。统计口径与队列列表一致，只返回计数，不含任何工单内容；
 * 系统管理员只统计软件工单，餐厅经理只统计授权餐厅的用餐工单，总经理持有
 * 全平台范围时统计两类工单。</p>
 *
 * @param pending    待受理数量
 * @param processing 处理中数量
 * @param closed     已关闭数量
 * @author order-system
 * @date 2026-12-03
 */
public record SupportManagementSummaryVO(
        long pending,
        long processing,
        long closed
) {
}
