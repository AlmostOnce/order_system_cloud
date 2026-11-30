package com.hbue.ordering.statistics.vo;

import java.util.List;

/**
 * 审计流水分页结果。
 *
 * @param records 当前页记录，按发生时间倒序
 * @param total   满足条件的总条数
 * @param page    当前页码，从 1 开始
 * @param size    每页条数
 * @author order-system
 * @date 2026-11-30
 */
public record AuditLogPageVO(
        List<AuditLogVO> records,
        long total,
        int page,
        int size
) {
}
