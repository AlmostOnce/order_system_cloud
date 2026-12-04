package com.hbue.ordering.notification.vo;

/**
 * 群发站内信的单批处理结果。
 *
 * @param total      本次请求去重后的收件人数
 * @param delivered  实际新写入的通知条数
 * @param duplicates 同一批次已发送过而跳过的条数
 * @author order-system
 * @date 2026-12-04
 */
public record BroadcastNotificationResultVO(int total, int delivered, int duplicates) {
}
