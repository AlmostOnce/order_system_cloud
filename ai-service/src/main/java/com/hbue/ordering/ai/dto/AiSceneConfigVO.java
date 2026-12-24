package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 管理端场景配置视图。
 *
 * <p>只暴露场景编码、启用状态、说明、场景级运行参数与更新时间；不包含任何 Prompt
 * 正文或模型密钥。场景编码与 {@code AiScene} 枚举一一对应，管理端不能通过接口新增
 * 未登记的场景。</p>
 *
 * <p>{@code timeoutMs}、{@code maxUserConcurrency}、{@code sceneDailyTokens} 为空表示
 * 该场景沿用全局配置默认值；{@code thinkingEnabled} 当前仅落库与展示，模型层尚未接入。</p>
 *
 * @param sceneCode          场景编码
 * @param enabled            是否启用
 * @param description        场景说明
 * @param timeoutMs          场景模型调用总超时（毫秒），为空表示沿用全局默认
 * @param maxUserConcurrency 单用户场景并发上限，为空表示沿用全局默认
 * @param sceneDailyTokens   单用户场景每日 token 上限，为空表示沿用全局默认
 * @param thinkingEnabled    是否开启思考模式（预留，当前仅落库与展示）
 * @param updatedAt          最近更新时间
 * @author order-system
 * @date 2026-12-18
 */
public record AiSceneConfigVO(
        String sceneCode,
        boolean enabled,
        String description,
        Integer timeoutMs,
        Integer maxUserConcurrency,
        Long sceneDailyTokens,
        boolean thinkingEnabled,
        LocalDateTime updatedAt
) {
}
