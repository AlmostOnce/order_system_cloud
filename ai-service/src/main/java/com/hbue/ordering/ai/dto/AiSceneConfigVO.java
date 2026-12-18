package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 管理端场景配置视图。
 *
 * <p>只暴露场景编码、启用状态、说明与更新时间；不包含任何 Prompt 正文或模型密钥。
 * 场景编码与 {@code AiScene} 枚举一一对应，管理端不能通过接口新增未登记的场景。</p>
 *
 * @param sceneCode   场景编码
 * @param enabled     是否启用
 * @param description 场景说明
 * @param updatedAt   最近更新时间
 * @author order-system
 * @date 2026-12-18
 */
public record AiSceneConfigVO(
        String sceneCode,
        boolean enabled,
        String description,
        LocalDateTime updatedAt
) {
}
