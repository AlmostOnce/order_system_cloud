package com.hbue.ordering.ai.model;

/**
 * 一次模型调用的 token 用量。
 *
 * <p>由 Spring AI 的 {@code ChatResponseMetadata.usage} 提取后，用于回写 Redis 配额和
 * 写入调用审计。三个值均保证非负：模型未返回用量时记为 0，不把 null 传播到
 * Redis 自增脚本或数据库无符号字段。</p>
 *
 * <p>本类型是服务内部值对象，不是 HTTP 接口契约，因此放在 {@code model} 包而不是
 * 长期对外的 DTO 包。</p>
 *
 * @param inputTokens    输入 token 数
 * @param outputTokens   输出 token 数
 * @param totalTokens    输入与输出合计，用于配额记账
 * @author order-system
 * @date 2026-12-17
 */
public record AiTokenUsage(int inputTokens, int outputTokens, int totalTokens) {

    /**
     * 模型没有返回用量时使用的零值。
     */
    public static final AiTokenUsage ZERO = new AiTokenUsage(0, 0, 0);
}
