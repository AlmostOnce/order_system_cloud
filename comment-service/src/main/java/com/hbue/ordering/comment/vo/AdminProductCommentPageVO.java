package com.hbue.ordering.comment.vo;

import java.util.List;

/**
 * 管理端菜品评价游标分页结果。
 *
 * <p>沿用公开评价的游标协议：{@code nextCursor} 为当前页最后一条评价的公开标识，
 * 仅当 {@code hasMore=true} 时非 null；客户端翻页时必须同时携带相同筛选条件，
 * 否则服务端按游标与筛选不匹配返回 400，避免静默返回空页。</p>
 *
 * @param items      当前页评价
 * @param nextCursor 下一页游标，无更多时为 null
 * @param hasMore    是否还有下一页
 * @author order-system
 * @date 2026-12-30
 */
public record AdminProductCommentPageVO(List<AdminProductCommentVO> items, String nextCursor, boolean hasMore) {
}
