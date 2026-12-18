package com.hbue.ordering.ai.service;

/**
 * 按模型提供方维度计数的熔断服务。
 *
 * <p><b>为什么按提供方而不是按模型</b>：Ollama、DashScope、OpenAI 兼容端点的故障域
 * 是各自的端点与网络路径，同一提供方下的不同模型名通常一起不可用。按提供方计数可以
 * 避免同一故障被多个模型名稀释，也避免把主模型与备用模型的状态混在一起。</p>
 *
 * <p><b>状态机</b>：关闭时正常放行，连续失败达到阈值后打开；冷却期内全部拒绝；冷却到期
 * 后只放行一个半开探测，探测成功则关闭并清零，探测失败立即重新打开。状态存 Redis，
 * 多实例共享同一份判断。</p>
 *
 * <p><b>失败语义与配额相反</b>：熔断状态存储不可用时按<b>放行</b>处理（fail-open），
 * 只记录告警与指标。原因是熔断是保护机制而不是成本闸门：真正决定「能不能调用」的
 * 配额与并发控制已经在更前面按失败关闭执行；若熔断状态读不到就把所有 AI 调用拒绝，
 * 等于把一次 Redis 抖动放大成 AI 全不可用。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
public interface AiCircuitBreaker {

    /**
     * 判断当前请求是否允许调用指定提供方。
     *
     * @param provider 提供方标识，来自配置而非请求参数
     * @return 放行决策；状态存储不可用时按放行处理
     */
    Decision allow(String provider);

    /**
     * 记录一次调用成功：清零连续失败并关闭熔断。
     *
     * @param provider 提供方标识
     */
    void recordSuccess(String provider);

    /**
     * 记录一次调用失败，达到阈值或探测失败时打开熔断。
     *
     * @param provider 提供方标识
     * @param probe    本次调用是否为半开探测
     */
    void recordFailure(String provider, boolean probe);

    /**
     * 放行决策。
     */
    enum Decision {

        /**
         * 正常放行：熔断关闭，或冷却已过且没有其它探测请求占用。
         */
        NORMAL,

        /**
         * 半开探测放行：冷却已过，本请求获得唯一的探测名额。
         */
        PROBE,

        /**
         * 拒绝：熔断打开中，或已有其它探测请求在途。
         */
        DENY
    }
}
