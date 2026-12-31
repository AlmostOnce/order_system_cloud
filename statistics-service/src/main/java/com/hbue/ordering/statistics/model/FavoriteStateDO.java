package com.hbue.ordering.statistics.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 菜品收藏当前状态投影行（statistics_favorite_states）。
 *
 * <p>主键为 {@code (product_id, user_hash)}：同一学生同一菜品只保留一行；
 * 取消收藏不删除行而是置 {@code active=false} 作为墓碑，防止迟到的旧收藏事件把已取消状态复活。
 * 总榜净收藏人数按 {@code active=1} 的行数直接统计。</p>
 */
@Data
public class FavoriteStateDO {
    /**
     * 菜品编号，仅记录 PRODUCT 类型收藏。
     */
    private Long productId;
    /**
     * HMAC-SHA256 用户去重哈希（64 位小写十六进制），统计库不保存明文用户编号。
     */
    private String userHash;
    /**
     * 来源发件箱自增编号，作为状态更新的数值版本；历史快照无事件时为 0。
     */
    private Long sourceVersion;
    /**
     * 当前是否仍收藏：true 收藏、false 已取消（墓碑）。
     */
    private Boolean active;
    /**
     * 最近一次状态变更业务时间，按 UTC+8 解释。
     */
    private LocalDateTime changedAt;
}
