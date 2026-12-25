package com.hbue.ordering.product.api.dto;

/**
 * 搜索多轮追问中的一轮历史上下文。
 *
 * <p>放在 product-api 是为了让 ai-service（生成合并意图）与 search-service（传递上下文、
 * 计算缓存键与降级合并）共用同一份结构，避免两侧各自定义内部 record 后出现字段名漂移。</p>
 *
 * <p><b>无状态设计</b>：服务端不维护跨请求的搜索会话表，由调用方在每次请求时携带最近若干轮
 * 已确认的历史查询与已归一化意图。这样既不引入会话过期与跨实例一致性问题，也不会把 A 用户的
 * 上下文串给 B 用户；上下文来源只可能来自调用方本次请求。</p>
 *
 * @param query  该轮用户原始查询（服务端会截断到最多 80 字符，与查询长度上限一致）
 * @param intent 该轮解析并确认过的检索意图；为空时按空意图处理
 * @author order-system
 * @date 2026-12-25
 */
public record SearchContextTurn(String query, SearchIntent intent) {

    /**
     * 单轮历史查询最大字符数，与搜索关键词和 naturalQuery 的 80 字符上限保持一致。
     */
    public static final int MAX_QUERY_LENGTH = 80;

    /**
     * 构造时归一化字段：null 查询转空串并截断超长文本（不劈开代理对），null 意图转空意图。
     */
    public SearchContextTurn {
        query = truncate(query == null ? "" : query.strip(), MAX_QUERY_LENGTH);
        intent = intent == null ? SearchIntent.empty() : intent;
    }

    /**
     * 安全截断字符串到指定 UTF-16 长度以内，若末尾落在高代理位则退一位，避免产生孤立代理字符。
     *
     * @param text 原字符串
     * @param max  最大 UTF-16 长度
     * @return 截断后的字符串
     */
    private static String truncate(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}
