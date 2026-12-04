package com.hbue.ordering.user.model;

import lombok.Data;

/**
 * 举报队列概览计数。
 *
 * <p>仅作为 Mapper 聚合查询的结果承载对象。前三个计数按「对象」去重，
 * {@code totalReports} 是明细条数——管理员处理的是对象，不是举报条数。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Data
public class ReportSummaryDO {

    /** 待受理对象数。 */
    private Long pending;

    /** 处理中对象数。 */
    private Long processing;

    /** 今日已处置对象数。 */
    private Long resolvedToday;

    /** 累计举报明细条数。 */
    private Long totalReports;
}
