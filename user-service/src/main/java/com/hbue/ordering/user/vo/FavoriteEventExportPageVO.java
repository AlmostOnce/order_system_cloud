package com.hbue.ordering.user.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 收藏事件发件箱历史回填的内部游标分页响应。
 *
 * <p>首屏固定一个发件箱编号上界 watermark，后续页只读取 {@code id <= watermark} 的固定范围，
 * 防止回填期间持续写入导致游标越界或漏读已分配但尚未提交的行。响应只对携带有效内部令牌的
 * 服务开放，包含用户内部编号，不得转发到网关或学生端接口。</p>
 *
 * @param watermark  首屏捕获的发件箱编号上界，后续页必须原样传回
 * @param items      当前页事件，按发件箱编号升序排列
 * @param nextCursor 下一页的 afterId 游标；无下一页时为 null
 * @param hasMore    是否还有下一页（多查一条判断，探测行不返回）
 */
public record FavoriteEventExportPageVO(long watermark, List<Item> items, Long nextCursor, boolean hasMore) {
    /**
     * 单条收藏变更事件。
     *
     * @param id         发件箱自增编号，作为事件版本号与分页游标
     * @param userId     用户库内部用户编号，仅内部服务可见
     * @param targetType PRODUCT 菜品或 WINDOW 店铺
     * @param targetId   菜品或窗口编号
     * @param active     true 收藏、false 取消
     * @param changedAt  用户库记录的变更时间，按 UTC+8 解释
     */
    public record Item(Long id, Long userId, String targetType, Long targetId,
                       Boolean active, LocalDateTime changedAt) {
    }
}
