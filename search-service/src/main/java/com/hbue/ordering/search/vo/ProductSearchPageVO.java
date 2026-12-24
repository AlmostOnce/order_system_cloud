package com.hbue.ordering.search.vo;

import java.util.List;

/**
 * 菜品搜索分页结果。
 *
 * <p>{@code keyword}、{@code page}、{@code size}、{@code total} 与 {@code items} 是原有字段，
 * 语义保持不变；新增的 {@code searchMode} 与 {@code degraded} 只描述服务端实际走过的检索
 * 路径，旧客户端忽略这两个字段即可，不影响既有解析。</p>
 *
 * <p>混合检索模式下 {@code total} 是融合后的候选数量，而不是 ES 的命中总数：融合结果经过
 * 实时回查与过滤（已下架、窗口停用、价格或口味不再满足）后条数会减少，因此该值只反映
 * 「还有多少候选可翻页」，不等于最终能展示多少条。</p>
 *
 * @param keyword    实际用于检索的关键词
 * @param page       当前页码
 * @param size       每页条数
 * @param total      候选总数
 * @param items      当前页菜品
 * @param searchMode 本次搜索实际使用的检索模式
 * @param degraded   本次搜索是否发生过降级
 */
public record ProductSearchPageVO(String keyword, int page, int size, long total,
                                  List<ProductSearchResultVO> items,
                                  SearchMode searchMode, boolean degraded) {
}
