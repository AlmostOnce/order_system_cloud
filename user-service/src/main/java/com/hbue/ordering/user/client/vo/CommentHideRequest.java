package com.hbue.ordering.user.client.vo;

/**
 * 举报处置隐藏讨论的内部请求体。
 *
 * <p>字段与评论服务 {@code CommentModerationInternalController.HideDiscussionRequest} 对齐：
 * {@code source} 标注处置来源（举报处置固定为 {@code REPORT:<reportId>}），
 * {@code operatorId} 是发起处置的管理员内部编号，两者都会写进评论服务的审计记录。</p>
 *
 * @param source     处置来源，固定为 {@code REPORT:<reportId>}
 * @param operatorId 发起处置的管理员用户编号
 * @author order-system
 * @date 2026-12-30
 */
public record CommentHideRequest(String source, Long operatorId) {
}
