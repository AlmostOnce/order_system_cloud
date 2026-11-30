package com.hbue.ordering.statistics.model;

import java.time.LocalDateTime;

/**
 * 审计流水查询条件。
 *
 * <p>所有字段可空，为空表示不参与过滤。{@code keyword} 会在动作码、服务名、
 * 目标类型、目标标识与角色编码上做模糊匹配，用于「这个人到底动过什么」这类
 * 说不上具体字段的排查。</p>
 *
 * @param from        发生时间下界（含）
 * @param to          发生时间上界（不含）
 * @param actorUserId 操作者用户 ID
 * @param action      动作码精确匹配
 * @param targetType  目标类型精确匹配
 * @param targetId    目标标识精确匹配
 * @param outcome     结果精确匹配
 * @param keyword     模糊关键词
 * @param page        页码，从 1 开始
 * @param size        每页条数
 * @author order-system
 * @date 2026-11-30
 */
public record AuditLogQuery(
        LocalDateTime from,
        LocalDateTime to,
        Long actorUserId,
        String action,
        String targetType,
        String targetId,
        String outcome,
        String keyword,
        int page,
        int size
) {
}
