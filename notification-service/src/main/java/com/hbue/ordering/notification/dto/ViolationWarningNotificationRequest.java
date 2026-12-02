package com.hbue.ordering.notification.dto;

/**
 * 平台治理警告站内信内部请求体（违规处置方案 §3.2）。
 *
 * <p>由用户服务在处罚升级制首违警告时调用。{@code eventId} 取前科记录标识
 * （形如 {@code violation:{前科ID}}），与接收人共同构成通知表唯一约束——
 * 调用方网络重试不会产生重复警告。</p>
 *
 * <p>不携带业务跳转标识（bizType/bizId）：警告针对的是账号本身而非某笔业务，
 * 消息中心展示纯文本即可。</p>
 *
 * @param recipientId 接收人内部用户编号（被警告的违规者本人）
 * @param eventId     幂等事件标识，取前科记录 ID
 * @param title       通知标题
 * @param content     通知正文
 * @author order-system
 * @date 2026-12-02
 */
public record ViolationWarningNotificationRequest(
        Long recipientId,
        String eventId,
        String title,
        String content
) {
}
