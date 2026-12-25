package com.hbue.ordering.ai.dto;

import com.hbue.ordering.product.api.dto.SearchIntent;

/**
 * 查询理解响应。
 *
 * <p>{@code intent} 是归一化（含多轮合并）后的结构化检索意图；{@code degraded} 用于表达「本次没有得到
 * 可用意图」。本服务在无法得到合法意图时直接以错误码 {@code AI_503_09} 结束，因此正常
 * 返回时 degraded 恒为 false。</p>
 *
 * <p>{@code promptVersion} 回传本次实际使用的 Prompt 版本号，供调用方写入意图缓存，
 * 便于出现解析偏差时追溯是哪一版提示词产生了该结果。</p>
 *
 * @param intent         结构化检索意图（多轮场景下已与历史槽位合并）
 * @param degraded       是否为降级结果
 * @param promptVersion  本次使用的 Prompt 版本号
 * @param rewrittenQuery 供向量召回使用的上下文改写句（历史查询 + 本轮追问拼接）；
 *                       单轮请求或旧版调用方不关注该字段时为 null，向量路此时继续使用原句
 * @author order-system
 * @date 2026-12-24
 */
public record AiSearchIntentResponse(SearchIntent intent, boolean degraded, int promptVersion,
                                     String rewrittenQuery) {

    /**
     * 兼容三参数响应的构造器。
     */
    public AiSearchIntentResponse(SearchIntent intent, boolean degraded, int promptVersion) {
        this(intent, degraded, promptVersion, null);
    }
}
