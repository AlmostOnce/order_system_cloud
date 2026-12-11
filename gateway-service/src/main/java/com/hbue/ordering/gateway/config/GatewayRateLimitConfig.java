package com.hbue.ordering.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Gateway Redis 限流配置。
 *
 * <p>为 Gateway 登录接口创建 Redis 令牌桶限流器，
 * 限流状态由 Redis 保存，因此多个 Gateway 实例共享同一限流额度。</p>
 *
 * @author order-system
 * @date 2026-09-25
 */
@Configuration
public class GatewayRateLimitConfig {

    /**
     * 创建登录接口使用的 Redis 令牌桶限流器。
     *
     * @param replenishRate   每秒补充的令牌数
     * @param burstCapacity   令牌桶最大容量
     * @param requestedTokens 每个请求消耗的令牌数
     * @return Redis 令牌桶限流器
     * @throws IllegalArgumentException 当参数小于 1，或单次消耗量超过桶容量时抛出
     */
    @Bean
    public RedisRateLimiter loginRedisRateLimiter(
            @Value("${gateway.rate-limit.login.replenish-rate:1}")
            int replenishRate,
            @Value("${gateway.rate-limit.login.burst-capacity:50}")
            int burstCapacity,
            @Value("${gateway.rate-limit.login.requested-tokens:10}")
            int requestedTokens
    ) {
        // 拒绝非法参数，避免应用以不可预期的限流规则启动。
        if (replenishRate < 1
                || burstCapacity < 1
                || requestedTokens < 1
                || requestedTokens > burstCapacity) {
            throw new IllegalArgumentException(
                    "Gateway 登录限流参数必须大于零，且 requested-tokens "
                            + "不能大于 burst-capacity"
            );
        }

        // 以令牌桶方式初始化限流器，具体数值由 application.yml 配置。
        return new RedisRateLimiter(
                replenishRate,
                burstCapacity,
                requestedTokens
        );
    }

    /**
     * 创建普通写接口的 Redis 令牌桶限流器。
     *
     * <p>按每秒补充 1 个令牌、单次请求消耗 1 个令牌计算，稳定速率是每分钟 60 次；
     * 桶容量 60 允许短时间突发 60 次。这里的阈值是上线初期的保守值，
     * 需要按真实用户规模标定后再调整。</p>
     *
     * @param replenishRate   每秒补充的令牌数
     * @param burstCapacity   令牌桶最大容量
     * @param requestedTokens 每个请求消耗的令牌数
     * @return 普通写接口限流器
     */
    @Bean
    public RedisRateLimiter generalWriteRedisRateLimiter(
            @Value("${gateway.rate-limit.write.replenish-rate:1}") int replenishRate,
            @Value("${gateway.rate-limit.write.burst-capacity:60}") int burstCapacity,
            @Value("${gateway.rate-limit.write.requested-tokens:1}") int requestedTokens
    ) {
        return writeLimiter(replenishRate, burstCapacity, requestedTokens);
    }

    /**
     * 创建互动类写接口（评论、聊天、工单等）的 Redis 令牌桶限流器。
     *
     * <p>仍然是每秒补充 1 个令牌，但每个请求消耗 6 个令牌，稳定速率约每分钟 10 次。
     * 桶容量按 6 的倍数配置，保证首次突发也是整次数而不是零头。</p>
     *
     * @param replenishRate   每秒补充的令牌数
     * @param burstCapacity   令牌桶最大容量
     * @param requestedTokens 每个请求消耗的令牌数
     * @return 互动类写接口限流器
     */
    @Bean
    public RedisRateLimiter interactionWriteRedisRateLimiter(
            @Value("${gateway.rate-limit.interaction.replenish-rate:1}") int replenishRate,
            @Value("${gateway.rate-limit.interaction.burst-capacity:60}") int burstCapacity,
            @Value("${gateway.rate-limit.interaction.requested-tokens:6}") int requestedTokens
    ) {
        return writeLimiter(replenishRate, burstCapacity, requestedTokens);
    }

    /**
     * 校验并构造写接口令牌桶。
     *
     * <p>参数校验与登录限流器保持一致：非法参数会让网关以不可预期的规则启动，
     * 必须在启动时直接失败，而不是运行期出现"限流永远不触发"。</p>
     *
     * @param replenishRate   每秒补充的令牌数
     * @param burstCapacity   令牌桶最大容量
     * @param requestedTokens 每个请求消耗的令牌数
     * @return 写接口限流器
     */
    private RedisRateLimiter writeLimiter(int replenishRate, int burstCapacity, int requestedTokens) {
        if (replenishRate < 1 || burstCapacity < 1 || requestedTokens < 1
                || requestedTokens > burstCapacity) {
            throw new IllegalArgumentException("Gateway 写接口限流参数必须大于零，且单次消耗量不能大于桶容量");
        }
        return new RedisRateLimiter(replenishRate, burstCapacity, requestedTokens);
    }
}
