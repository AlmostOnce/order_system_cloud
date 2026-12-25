package com.hbue.ordering.search.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * 查询理解客户端。
 *
 * <p>调用 AI 服务把自然语言查询解析为结构化检索意图。透传当前学生的 Authorization：
 * AI 服务据此完成身份与角色校验，学生令牌失效时不会因为「内部调用」而放行。</p>
 *
 * <p>调用失败（超时、AI 服务不可用、返回不合法）由上层按降级处理，不会中断搜索本身。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@FeignClient(name = "ai-service", contextId = "searchAiSearchIntentClient")
public interface AiSearchIntentClient {

    /**
     * 解析查询意图。
     *
     * @param authorization 当前请求的 Authorization 头原文
     * @param request       查询内容与可选的多轮上下文
     * @return 结构化检索意图
     */
    @PostMapping("/ai/search/understand")
    ApiResponse<IntentResponse> understand(@RequestHeader("Authorization") String authorization,
                                           @RequestBody UnderstandRequest request);

    /**
     * 查询理解请求体。
     *
     * @param query   本轮用户原始查询
     * @param context 最近多轮搜索上下文，为空列表时与单轮请求完全兼容
     */
    record UnderstandRequest(String query, List<SearchContextTurn> context) {

        /**
         * 兼容单轮请求的一参数构造器。
         */
        public UnderstandRequest(String query) {
            this(query, List.of());
        }

        public UnderstandRequest {
            context = context == null ? List.of() : List.copyOf(context);
        }
    }

    /**
     * 查询理解响应。只读取意图、降级标记、Prompt 版本与可选的向量改写句。
     *
     * <p>{@code promptVersion} 与 {@code rewrittenQuery} 允许为空以兼容滚动发布期间尚未返回这些字段的旧版 ai-service。</p>
     *
     * @param intent         结构化检索意图
     * @param degraded       是否为降级结果
     * @param promptVersion  本次使用的 Prompt 版本号，缺失时为 null
     * @param rewrittenQuery 多轮上下文改写句（供向量召回使用），旧版 ai-service 不返回时为 null
     */
    record IntentResponse(SearchIntent intent, boolean degraded, Integer promptVersion, String rewrittenQuery) {

        /**
         * 兼容三参数响应的构造器。
         */
        public IntentResponse(SearchIntent intent, boolean degraded, Integer promptVersion) {
            this(intent, degraded, promptVersion, null);
        }
    }
}
