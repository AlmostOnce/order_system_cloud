package com.hbue.ordering.support.vo;

/**
 * 工单向量手动补索引结果汇总。
 *
 * @param scanned     本批扫描工单数
 * @param changed     实际重算向量并写入的条数
 * @param unchanged  内容未变化跳过的条数
 * @param failed     本批索引失败的条数（失败项可下轮或重试补齐）
 * @param nextBeforeId 下一批游标（内部主键），无更多数据时为空
 * @param hasMore     是否还有后续批次
 */
public record TicketIndexBackfillVO(int scanned, int changed, int unchanged,
                                    int failed, Long nextBeforeId, boolean hasMore) {
}
