package com.hbue.ordering.search.vo;

/**
 * 搜索结果的执行模式。
 *
 * <p>用于前端灰度观测与排障：同一个搜索请求在不同依赖可用性下会走不同路径，
 * 只看结果无法区分「关键词本来就没匹配到」与「语义链路降级了」。该字段只描述服务端
 * 实际走过的路径，不含内部异常细节。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public enum SearchMode {

    /**
     * 纯关键词检索：没有自然语言查询，或语义链路未启用。
     */
    KEYWORD,

    /**
     * 查询理解 + 关键词检索：已解析意图并用于过滤，但没有启用向量召回。
     */
    INTENT,

    /**
     * 混合检索：关键词与向量两路召回后经 RRF 融合。
     */
    HYBRID,

    /**
     * 混合检索降级：向量召回不可用，结果回退为纯关键词候选。
     */
    HYBRID_FALLBACK_KEYWORD,

    /**
     * 混合检索降级：ES 关键词召回不可用但向量召回可用，结果只来自向量候选。
     */
    HYBRID_FALLBACK_VECTOR
}
