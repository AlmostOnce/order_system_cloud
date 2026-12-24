package com.hbue.ordering.product.api.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 自然语言查询的结构化检索意图。
 *
 * <p>AI 查询理解把「清淡不辣、十五块以内」这类自然语句拆成可执行的检索条件：
 * 关键词用于补充 ES 关键词路，价格区间与口味标签用于结构化过滤，窗口与分类用于范围限定。
 * 该结构同时被 ai-service（生成）与 search-service（校验与执行）使用，放在 product-api
 * 是为了让两侧共用同一份契约，避免各维护一套字段定义后出现口径漂移。</p>
 *
 * <p><b>该对象不承载商品事实</b>：价格与口味只是用户表达出来的检索条件，不是商品当前
 * 的真实价格与实际口味；真正的商品事实始终由 product-service 实时数据决定。</p>
 *
 * <p>所有字段都可能为空：模型没有抽取出任何条件时就是空意图，等价于不额外过滤。
 * 构造时会把列表字段归一化为不可变空列表，避免调用方到处判空。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public record SearchIntent(
        List<String> keywords,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        List<String> tasteTags,
        List<String> excludeTasteTags,
        Long windowId,
        Long categoryId
) {

    /**
     * 归一化列表字段，保证对外只暴露不可变列表。
     *
     * <p>模型输出与缓存反序列化都可能给出 null；这里统一转成空列表，让下游过滤逻辑
     * 可以直接遍历，不必在每一处重复判空。</p>
     */
    public SearchIntent {
        keywords = keywords == null ? List.of() : List.copyOf(keywords);
        tasteTags = tasteTags == null ? List.of() : List.copyOf(tasteTags);
        excludeTasteTags = excludeTasteTags == null ? List.of() : List.copyOf(excludeTasteTags);
    }

    /**
     * 构造空意图。
     *
     * <p>用于「模型没有抽取出任何条件」以及「查询理解失败后按原句关键词兜底」两种情形，
     * 二者对检索链路的影响完全一致：不附加任何结构化过滤。</p>
     *
     * @return 不含任何条件的意图
     */
    public static SearchIntent empty() {
        return new SearchIntent(List.of(), null, null, List.of(), List.of(), null, null);
    }
}
