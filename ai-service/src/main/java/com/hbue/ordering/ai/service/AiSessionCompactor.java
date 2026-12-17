package com.hbue.ordering.ai.service;

/**
 * 会话压缩端口。
 *
 * <p>会话历史不能无限增长：超过预算后把更早的对话折成摘要，窗口内保留原文，模型
 * 看到的上下文规模因此保持有界。压缩需要额外一次模型调用（生成摘要），所以必须
 * 在回答返回之后异步执行：不能把摘要耗时叠加到用户等待上，也不计入用户配额，
 * 只按独立场景码写调用审计，使这部分成本可归因。</p>
 *
 * <p>失败按「保留更小窗口继续回答」降级：装载历史时本来就按轮数与 token 预算裁剪，
 * 因此即使压缩一直失败，模型看到的上下文仍然有界。连续失败达到上限后停止往会话写
 * 历史，避免事件表在下游故障期间无限膨胀；冷却结束后自动恢复。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiSessionCompactor {

    /**
     * 异步触发会话压缩。
     *
     * <p>实现必须是尽力而为：压缩失败只记录日志，绝不能影响已经返回给用户的回答。
     * 未到触发条件时不产生任何模型调用。</p>
     *
     * @param sessionId 会话标识
     * @param userId    会话归属用户内部编号，用于压缩调用的成本审计
     */
    void compactAsync(String sessionId, long userId);

    /**
     * 判断该会话当前是否仍允许写入历史。
     *
     * <p>连续压缩失败达到上限后返回 false：此时不再往事件表追加新事件，防止故障
     * 期间事件表无限膨胀。调用方据此跳过写入，本轮对话照常回答，只是不再被记住。</p>
     *
     * @param sessionId 会话标识
     * @return 允许写入历史返回 true
     */
    boolean allowHistoryWrite(String sessionId);
}
