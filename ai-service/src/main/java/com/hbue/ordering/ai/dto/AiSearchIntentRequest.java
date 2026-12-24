package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 查询理解请求。
 *
 * <p>只接收用户的一句自然语言查询；不接受 Prompt、模型、场景或用户身份参数，
 * 场景与模型一律由服务端配置决定。</p>
 *
 * @param query 用户原始查询，最长 80 字符，与搜索服务关键词长度约束保持一致
 * @author order-system
 * @date 2026-12-24
 */
public record AiSearchIntentRequest(
        @NotBlank(message = "查询内容不能为空")
        @Size(max = 80, message = "查询内容不能超过 80 个字符")
        String query) {
}
