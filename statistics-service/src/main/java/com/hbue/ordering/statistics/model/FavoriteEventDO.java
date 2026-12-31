package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 收藏/取消事件事实行（statistics_favorite_events）。
 *
 * <p>只追加不更新，用于月榜/周榜按 {@code active=1} 且 {@code changed_at} 落在周期内
 * 去重统计新增收藏人数；{@code event_id} 主键与 {@code source_version} 唯一键双重保证
 * 同一发件箱事件只落一行。</p>
 */
@Data
public class FavoriteEventDO {
    /**
     * 稳定事件键，格式 {@code favorite:{outbox自增id}}。
     */
    private String eventId;
    /**
     * 发件箱自增编号，作为状态更新的数值版本。
     */
    private Long sourceVersion;
    /**
     * 被收藏菜品编号，仅记录 PRODUCT 类型。
     */
    private Long productId;
    /**
     * HMAC-SHA256 用户去重哈希。
     */
    private String userHash;
    /**
     * 本次事件动作：true 收藏、false 取消；月/周新增只统计 true。
     */
    private Boolean active;
    /**
     * 用户库发件箱记录的业务变更时间，按 UTC+8 解释，用于归属自然月/自然周。
     */
    private LocalDateTime changedAt;
}
