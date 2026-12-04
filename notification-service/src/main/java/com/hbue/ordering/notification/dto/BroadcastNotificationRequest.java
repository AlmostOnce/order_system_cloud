package com.hbue.ordering.notification.dto;

import java.util.List;

/**
 * 管理员群发站内信的内部请求体。
 *
 * <p>用户服务负责鉴权、解析收件人范围并按批调用；通知服务只按给定的内部用户编号
 * 落库，不再自行查询账号，避免把账号目录能力暴露到通知服务。</p>
 *
 * <p>{@code batchId} 由发起端生成，与接收人编号共同构成幂等键：同一批次重试不会
 * 给同一账号重复投递，但更换批次号就是一次新的群发。</p>
 *
 * @param batchId      批次标识，8~64 位字母数字、下划线或连字符
 * @param recipientIds 收件人内部用户编号，单次不超过 500 个
 * @param title        通知标题
 * @param content      通知正文
 * @author order-system
 * @date 2026-12-04
 */
public record BroadcastNotificationRequest(
        String batchId,
        List<Long> recipientIds,
        String title,
        String content
) {
}
