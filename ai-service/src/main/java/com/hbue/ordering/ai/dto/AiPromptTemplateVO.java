package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 管理端 Prompt 版本视图。
 *
 * <p>仅 SYSTEM_ADMIN 可见，包含模板正文用于编辑与对比；不包含用户输入、模型回答
 * 或任何密钥。状态取值：DRAFT 草稿、ACTIVE 启用、ARCHIVED 已归档。</p>
 *
 * @param id        主键
 * @param code      Prompt 编码（当前等于场景编码）
 * @param version   版本号
 * @param content   系统提示词正文
 * @param status    状态
 * @param remark    版本说明
 * @param createdAt 创建时间
 * @author order-system
 * @date 2026-12-18
 */
public record AiPromptTemplateVO(
        Long id,
        String code,
        int version,
        String content,
        String status,
        String remark,
        LocalDateTime createdAt
) {
}
