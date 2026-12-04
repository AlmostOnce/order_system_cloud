package com.hbue.ordering.file.vo;

import java.util.List;

/**
 * 管理端图片黑名单游标分页结果。
 *
 * <p>{@code nextCursor} 只在 {@code hasMore} 为 true 时返回，客户端原样回传即可；
 * 下一页由服务端按主键倒序继续取，不使用页码，避免黑名单增删时跳行或重复。</p>
 *
 * @param items      当前页记录
 * @param nextCursor 下一页游标；没有更多数据时为 null
 * @param hasMore    是否还有下一页
 * @author order-system
 * @date 2026-12-01
 */
public record FileBlacklistPageVO(
        List<FileBlacklistItemVO> items,
        String nextCursor,
        boolean hasMore
) {
}
