package com.hbue.ordering.user.dto.request;

import java.util.List;

/**
 * 系统管理员群发站内信请求体。
 *
 * <p>收件人范围二选一：按角色（roleCode）或按指定账号（userUuids）。服务端只接受
 * 已定义的角色编码，且不会把客户端传入的范围当作越权放大通道；真正的账号解析在
 * 本地用户库完成，通知服务只接收内部用户编号。</p>
 *
 * @param batchId   批次标识，8~64 位字母数字、下划线或连字符；同一批次重试不会重复投递
 * @param roleCode  收件人角色，为空时按 userUuids 精确发送
 * @param userUuids 指定账号的对外标识，最多 200 个
 * @param title     通知标题
 * @param content   通知正文
 * @author order-system
 * @date 2026-12-04
 */
public record AdminBroadcastRequest(
        String batchId,
        String roleCode,
        List<String> userUuids,
        String title,
        String content
) {
}
