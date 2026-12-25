package com.hbue.ordering.ai.dto;

import com.hbue.ordering.product.api.dto.SearchContextTurn;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 查询理解请求。
 *
 * <p>只接收用户的一句自然语言查询及可选的多轮历史上下文；不接受 Prompt、模型、场景或用户身份参数，
 * 场景与模型一律由服务端配置决定，用户身份只取 JWT 主体。</p>
 *
 * @param query   用户本轮原始查询，最长 80 字符，与搜索服务关键词长度约束保持一致
 * @param context 最近若干轮搜索历史（可选，服务端只保留最近 3 轮）；为空时退化为单轮查询理解，
 *                历史里的查询与意图同样视为不可信用户输入处理
 * @author order-system
 * @date 2026-12-24
 */
public record AiSearchIntentRequest(
        @NotBlank(message = "查询内容不能为空")
        @Size(max = 80, message = "查询内容不能超过 80 个字符")
        String query,
        @Size(max = 3, message = "上下文最多保留 3 轮")
        List<SearchContextTurn> context) {

    /**
     * 兼容单轮调用方的紧凑构造器：不带上下文时等价于空上下文列表。
     *
     * @param query 用户本轮原始查询
     */
    public AiSearchIntentRequest(String query) {
        this(query, List.of());
    }

    /**
     * 归一化上下文 null 值，避免服务层重复判空。
     */
    public AiSearchIntentRequest {
        context = context == null ? List.of() : List.copyOf(context);
    }
}
