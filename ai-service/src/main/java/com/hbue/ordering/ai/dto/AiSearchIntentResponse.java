package com.hbue.ordering.ai.dto;

import com.hbue.ordering.product.api.dto.SearchIntent;

/**
 * 查询理解响应。
 *
 * <p>{@code intent} 是归一化后的结构化检索意图；{@code degraded} 用于表达「本次没有得到
 * 可用意图」。本服务在无法得到合法意图时直接以错误码 {@code AI_503_09} 结束，因此正常
 * 返回时 degraded 恒为 false，保留该字段是为了让调用方在契约上有一致的降级表达位，
 * 后续若改为「返回空意图 + 降级标记」也不必再改契约。</p>
 *
 * <p>{@code promptVersion} 回传本次实际使用的 Prompt 版本号，供调用方写入意图缓存，
 * 便于出现解析偏差时追溯是哪一版提示词产生了该结果。</p>
 *
 * @param intent        结构化检索意图
 * @param degraded      是否为降级结果
 * @param promptVersion 本次使用的 Prompt 版本号
 * @author order-system
 * @date 2026-12-24
 */
public record AiSearchIntentResponse(SearchIntent intent, boolean degraded, int promptVersion) {
}
