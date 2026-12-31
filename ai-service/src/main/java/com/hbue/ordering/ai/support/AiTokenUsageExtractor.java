package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.model.AiTokenUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * 模型响应中的 token 用量提取器。
 *
 * <p>部分提供方只填 input/output 而把 total 留空或置零，这里至少按两者之和记账，
 * 避免配额被少计；若提供方的 total 反而更大，以提供方值为准。三个值统一归零处理，
 * 不把 {@code null} 传播到 Redis 自增脚本或数据库无符号字段。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public final class AiTokenUsageExtractor {

    /**
     * 禁止实例化工具类。
     */
    private AiTokenUsageExtractor() {
    }

    /**
     * 从响应元数据中提取 token 用量。
     *
     * @param response 模型响应，可为空
     * @return 规范化后的 token 用量；响应或元数据缺失时返回零值
     */
    public static AiTokenUsage from(ChatResponse response) {
        if (response == null || response.getMetadata() == null
                || response.getMetadata().getUsage() == null) {
            return AiTokenUsage.ZERO;
        }
        Usage usage = response.getMetadata().getUsage();
        int input = nonNegative(usage.getPromptTokens());
        int output = nonNegative(usage.getCompletionTokens());
        int total = nonNegative(usage.getTotalTokens());
        total = Math.max(total, input + output);
        return new AiTokenUsage(input, output, total);
    }

    /**
     * 将可空的 token 计数转为非负整数。
     *
     * @param value 原始值，可空
     * @return 非负整数；空值按 0 处理
     */
    private static int nonNegative(Integer value) {
        return value == null ? 0 : Math.max(value, 0);
    }
}
