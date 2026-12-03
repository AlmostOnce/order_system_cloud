package com.hbue.ordering.order.vo;

/**
 * 退款待办计数。
 *
 * <p>与退款管理队列保持同一角色口径：档口负责人统计本人授权档口的待审批
 * 退款（{@code PENDING}）；餐厅经理与总经理统计学生升级后的争议退款
 * （{@code APPEALED}），总经理持有全平台范围时统计全平台。两个字段不会
 * 同时有值，前端按角色只展示对应的一项。</p>
 *
 * @param pendingApproval 档口负责人可见的待审批退款数
 * @param escalated       经理与总经理可见的争议退款数
 * @author order-system
 * @date 2026-12-03
 */
public record RefundQueueSummaryVO(
        long pendingApproval,
        long escalated
) {
}
