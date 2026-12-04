package com.hbue.ordering.user.vo;

/**
 * 举报队列概览，供页面页头与侧栏角标使用。
 *
 * @param pending      待受理对象数
 * @param processing   处理中对象数
 * @param resolvedToday 今日已处置对象数
 * @param totalReports 累计举报明细条数
 * @author order-system
 * @date 2026-12-04
 */
public record ReportSummaryVO(
        long pending,
        long processing,
        long resolvedToday,
        long totalReports
) {
}
