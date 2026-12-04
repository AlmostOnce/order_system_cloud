package com.hbue.ordering.user.vo;

import java.util.List;

/**
 * 管理端余额流水的游标分页结果。
 *
 * <p>翻页按 {@code record_id} 倒序，用「上一页最后一条的 record_id」作为下一页
 * 游标，而不是页码或偏移量：翻页期间若新增流水，偏移分页会把同一条记录
 * 重复返回或直接跳过，游标分页不会。</p>
 *
 * @param items      本页流水，按 record_id 倒序
 * @param nextCursor 下一页游标；hasMore=false 时为 null
 * @param hasMore    是否还有更多流水
 * @author order-system
 * @date 2026-12-04
 */
public record AdminBalanceRecordPageVO(
        List<AdminBalanceRecordVO> items,
        Long nextCursor,
        boolean hasMore
) {
}
