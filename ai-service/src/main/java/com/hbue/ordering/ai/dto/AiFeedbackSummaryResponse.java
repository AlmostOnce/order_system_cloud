package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端 AI 反馈汇总响应。
 *
 * @param days           统计天数
 * @param fromTime       统计起始时间（含）
 * @param toTime         统计结束时间（含）
 * @param sceneFilter    可选场景筛选；为空表示全部场景
 * @param totalCount     时间窗内反馈总数
 * @param positiveCount  时间窗内赞数
 * @param negativeCount  时间窗内踩数
 * @param negativeRate   整体负面率（0~1，总数为 0 时为 0）
 * @param items          按场景 / 提供方 / 模型聚合的明细
 * @param topReasons     负面反馈高频原因分布
 * @author order-system
 * @date 2026-12-21
 */
public record AiFeedbackSummaryResponse(
        int days,
        LocalDateTime fromTime,
        LocalDateTime toTime,
        String sceneFilter,
        long totalCount,
        long positiveCount,
        long negativeCount,
        double negativeRate,
        List<Item> items,
        List<ReasonItem> topReasons
) {

    /**
     * 按场景 / 提供方 / 模型聚合的反馈明细项。
     *
     * @param sceneCode     场景编码
     * @param provider      模型提供方
     * @param model         模型名称
     * @param totalCount    反馈总数
     * @param positiveCount 赞数
     * @param negativeCount 踩数
     * @param negativeRate  负面率（0~1）
     */
    public record Item(
            String sceneCode,
            String provider,
            String model,
            long totalCount,
            long positiveCount,
            long negativeCount,
            double negativeRate
    ) {
    }

    /**
     * 负面反馈原因分布项。
     *
     * @param reason 原因文本
     * @param count  出现次数
     */
    public record ReasonItem(String reason, long count) {
    }
}
