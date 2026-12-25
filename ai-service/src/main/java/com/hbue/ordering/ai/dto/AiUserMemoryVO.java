package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 用户可见的长期偏好记忆条目。
 *
 * <p>只返回正文、类型、来源、过期与创建时间；不返回向量主键、内容哈希、集合名等
 * 内部实现字段，也不返回用户编号（条目归属由当前登录身份隐式确定）。</p>
 *
 * @param id         记忆主键，删除单条时使用
 * @param content    记忆正文（已脱敏、限长）
 * @param memoryType 记忆类型，当前固定为 EXPLICIT_PREFERENCE
 * @param source     写入来源：USER_STATEMENT / BUSINESS_CONFIRMED / ADMIN
 * @param expiresAt  固定过期时间
 * @param createdAt  创建时间
 * @author order-system
 * @date 2026-12-25
 */
public record AiUserMemoryVO(
        Long id,
        String content,
        String memoryType,
        String source,
        LocalDateTime expiresAt,
        LocalDateTime createdAt) {
}
