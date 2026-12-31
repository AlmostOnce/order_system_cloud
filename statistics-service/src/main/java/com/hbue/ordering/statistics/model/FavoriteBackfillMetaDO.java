package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 收藏榜历史回填进度元数据（statistics_favorite_backfill_meta），固定单行 {@code meta_id=1}。
 *
 * <p>用于支持回填中断后续跑：{@code lastEventId} 记录已从发件箱回放到的编号上界，
 * {@code snapshotCompleted} 标记当前有效收藏快照是否补齐老收藏，
 * {@code backfillCompletedAt} 非空表示首次全量回填完成。</p>
 */
@Data
public class FavoriteBackfillMetaDO {
    /**
     * 固定单行主键，值为 1。
     */
    private Integer metaId;
    /**
     * 已从 outbox 回放到的事件自增编号上界。
     */
    private Long lastEventId;
    /**
     * 当前有效收藏快照是否已补齐（用于 sourceVersion=0 的老收藏）。
     */
    private Boolean snapshotCompleted;
    /**
     * 首次全量回填完成时间；为空表示尚未完成。
     */
    private LocalDateTime backfillCompletedAt;
}
