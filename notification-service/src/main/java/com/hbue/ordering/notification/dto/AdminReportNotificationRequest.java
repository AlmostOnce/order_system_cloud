package com.hbue.ordering.notification.dto;

/**
 * 管理员举报通知内部请求体。
 *
 * <p>通知服务按举报类型生成文案，调用方只传事实字段；{@code eventId} 取举报记录 ID，
 * 与接收人共同构成唯一键，保证重试不会给同一个管理员重复发同一条举报。</p>
 *
 * @param recipientId 接收管理员内部用户 ID
 * @param eventId     幂等事件标识，形如 content-report:123
 * @param targetType  举报对象类型代码
 * @param targetId    对象公开标识
 * @param targetContent 被举报内容快照；消息只展示摘要，完整内容在举报受理页查看
 * @param reportType  举报类型代码
 * @param reportCount 该对象当前累计举报次数
 * @author order-system
 * @date 2026-12-03
 */
public record AdminReportNotificationRequest(
        Long recipientId,
        String eventId,
        String targetType,
        String targetId,
        String targetContent,
        String reportType,
        long reportCount
) {
}
