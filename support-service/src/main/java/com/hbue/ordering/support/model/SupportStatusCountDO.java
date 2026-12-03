package com.hbue.ordering.support.model;

import lombok.Data;

/**
 * 工单状态计数行。
 *
 * <p>只承载分组统计结果，供管理端待办计数接口使用；不是接口响应类型，
 * 不返回工单内容。{@code status} 为 {@code support_ticket.status} 的稳定编码，
 * {@code total} 为该状态下的工单数量。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
public class SupportStatusCountDO {

    /**
     * 工单状态编码，取值 PENDING / PROCESSING / CLOSED。
     */
    private String status;

    /**
     * 该状态下的工单数量。
     */
    private Long total;
}
