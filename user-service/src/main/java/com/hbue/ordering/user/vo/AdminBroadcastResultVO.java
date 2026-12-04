package com.hbue.ordering.user.vo;

/**
 * 群发站内信结果。
 *
 * @param audience 解析到的未注销收件人数（去重后）
 * @param delivered 实际写入的通知条数
 * @param duplicates 同一批次已投递而跳过的条数
 * @author order-system
 * @date 2026-12-04
 */
public record AdminBroadcastResultVO(int audience, int delivered, int duplicates) {
}
