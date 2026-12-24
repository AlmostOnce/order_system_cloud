package com.hbue.ordering.search.service;

import com.hbue.ordering.product.api.dto.SearchIntent;

/**
 * 检索意图解析服务。
 *
 * <p>把自然语言查询转换为结构化检索意图。解析失败（AI 服务不可用、超时、返回不合法）
 * 不抛异常，而是返回「降级 + 空意图」，由调用方继续用原句做关键词检索：语义链路是
 * 增强能力，不能因为它不可用就让学生搜不到菜。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface SearchIntentResolver {

    /**
     * 解析查询意图。
     *
     * @param authorization 当前请求的 Authorization 头原文；为空时无法调用 AI 服务，
     *                      直接按降级处理
     * @param naturalQuery  自然语言查询
     * @return 解析结果，包含意图、降级标记与降级原因
     */
    ResolvedIntent resolve(String authorization, String naturalQuery);

    /**
     * 意图解析结果。
     *
     * @param intent        结构化检索意图；降级时为空意图
     * @param degraded      是否发生降级
     * @param degradedReason 降级原因，取值为 INTENT_DISABLED、CACHE_MISS、INTENT_CALL_FAILED
     *                       或 INTENT_INVALID_RESPONSE，仅用于日志与指标，不返回前端
     */
    record ResolvedIntent(SearchIntent intent, boolean degraded, String degradedReason) {
    }
}
