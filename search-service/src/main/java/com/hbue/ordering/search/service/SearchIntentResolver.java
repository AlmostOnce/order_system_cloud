package com.hbue.ordering.search.service;

import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;

import java.util.List;

/**
 * 检索意图解析服务。
 *
 * <p>把自然语言查询转换为结构化检索意图。解析失败（AI 服务不可用、超时、返回不合法）
 * 不抛异常，而是返回「降级 + 兜底意图」（单轮为空意图，多轮为历史槽位确定性继承），
 * 由调用方继续走关键词检索：语义链路是增强能力，不能因为它不可用就让学生搜不到菜。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface SearchIntentResolver {

    /**
     * 单轮解析查询意图（无多轮上下文）。
     *
     * @param authorization 当前请求的 Authorization 头原文；为空时无法调用 AI 服务，直接按降级处理
     * @param naturalQuery  自然语言查询
     * @return 解析结果，包含意图、降级标记与降级原因
     */
    ResolvedIntent resolve(String authorization, String naturalQuery);

    /**
     * 多轮解析查询意图：把本轮追问与历史上下文合并，缓存键同时纳入上下文摘要。
     *
     * @param authorization 当前请求的 Authorization 头原文
     * @param naturalQuery  本轮自然语言追问
     * @param context       最近多轮搜索上下文，可为空（等价于单轮）
     * @return 解析结果，包含合并后意图、降级标记、降级原因与可选的上下文改写句
     */
    ResolvedIntent resolve(String authorization, String naturalQuery, List<SearchContextTurn> context);

    /**
     * 意图解析结果。
     *
     * @param intent         结构化检索意图
     * @param degraded       是否发生降级
     * @param degradedReason 降级原因，取值为 INTENT_DISABLED、CACHE_HIT、CACHE_MISS、INTENT_CALL_FAILED
     *                       或 INTENT_INVALID_RESPONSE，仅用于日志与指标，不返回前端
     * @param rewrittenQuery 多轮上下文改写句，供向量召回使用；无上下文或无可用改写句时为 null
     */
    record ResolvedIntent(SearchIntent intent, boolean degraded, String degradedReason, String rewrittenQuery) {

        /**
         * 兼容三参数构造器。
         */
        public ResolvedIntent(SearchIntent intent, boolean degraded, String degradedReason) {
            this(intent, degraded, degradedReason, null);
        }
    }
}
