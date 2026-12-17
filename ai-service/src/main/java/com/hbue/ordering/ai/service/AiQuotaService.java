package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * AI token 配额服务。
 *
 * <p>采用「调用前预检、调用后按实际用量回写」的记账方式：预检读取用户与全平台的
 * 当日计数，任一项达到上限就拒绝调用；调用结束后按模型返回的 Usage 把本次 token
 * 同时累加到两个 Key。用量来自模型响应而不是预估，避免简单问答被高估或被复杂
 * 请求低估。预检与回写之间并非严格原子预留，极端并发下可能有一小段超额，后续
 * 引入服务级并发信号量后再收紧；当前先保证不调用模型就没有消耗。</p>
 *
 * <p>配额 Key 带自然日序号，并在首次写入时通过 Lua 原子设置到次日零点的 TTL，
 * 因此跨天自动重置、无需定时清理。Key 按用户与全局分开，全局预算是最后一道
 * 成本兜底。Redis 不可用时对调用前预检按失败关闭处理：不能确认成本上限就不放行
 * 模型请求；调用后的回写失败只记错误日志，不把已经消耗的模型调用伪装成失败。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiQuotaService {

    /**
     * 日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AiQuotaService.class);

    /**
     * 用户级配额 Key 前缀，后接自然日与内部用户编号。
     */
    static final String USER_KEY_PREFIX = "ai:quota:user:";

    /**
     * 全平台配额 Key 前缀，后接自然日。
     */
    static final String GLOBAL_KEY_PREFIX = "ai:quota:global:";

    /**
     * 同时累加用户与全平台计数，并在 Key 尚无过期时间时补设 TTL 的 Lua 脚本。
     *
     * <p>两条 INCRBY 放在同一脚本里，保证一次模型调用的用户与全局用量要么都增加、
     * 要么都不增加；TTL 判断用 TTL &lt; 0（存在但未设置过期时间），避免每次调用
     * 都延长过期时间。</p>
     */
    private static final DefaultRedisScript<Long> INCREMENT_BOTH_SCRIPT = new DefaultRedisScript<>(
            "local userCount = redis.call('INCRBY', KEYS[1], ARGV[1]); "
                    + "local globalCount = redis.call('INCRBY', KEYS[2], ARGV[1]); "
                    + "if redis.call('TTL', KEYS[1]) < 0 then "
                    + "redis.call('PEXPIRE', KEYS[1], ARGV[2]); end; "
                    + "if redis.call('TTL', KEYS[2]) < 0 then "
                    + "redis.call('PEXPIRE', KEYS[2], ARGV[2]); end; "
                    + "return userCount;",
            Long.class
    );

    /**
     * Redis 基础操作组件。
     */
    private final RedisOperationsService redis;

    /**
     * AI 业务参数配置。
     */
    private final AiProperties properties;

    /**
     * 计算配额自然日边界所用的时区。
     */
    private final ZoneId quotaZone;

    /**
     * 创建配额服务。
     *
     * @param redis      Redis 基础操作组件
     * @param properties AI 业务参数配置
     */
    public AiQuotaService(RedisOperationsService redis, AiProperties properties) {
        this.redis = redis;
        this.properties = properties;
        this.quotaZone = ZoneId.of(properties.getQuota().getZone());
    }

    /**
     * 在调用模型前检查用户与全平台当日 token 配额。
     *
     * @param userId 内部用户编号
     * @throws BusinessException 用户或全局配额已用完，或配额存储不可用时抛出
     */
    public void assertWithinQuota(long userId) {
        LocalDate today = LocalDate.now(quotaZone);
        try {
            long userUsed = readCounter(userKey(today, userId));
            if (userUsed >= properties.getQuota().getUserDailyTokens()) {
                throw new BusinessException(AiErrorCode.USER_QUOTA_EXCEEDED);
            }
            long globalUsed = readCounter(globalKey(today));
            if (globalUsed >= properties.getQuota().getGlobalDailyTokens()) {
                throw new BusinessException(AiErrorCode.GLOBAL_QUOTA_EXCEEDED);
            }
        } catch (BusinessException exception) {
            // 配额不足是预期业务结果，不能被当成 Redis 故障再包一层。
            throw exception;
        } catch (RuntimeException exception) {
            // 读取失败时无法确认成本上限，按失败关闭处理，不放行不受控的模型调用。
            log.error("读取 AI 配额失败，已拒绝本次模型调用", exception);
            throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
        }
    }

    /**
     * 在模型调用完成后按实际 token 用量回写用户与全平台计数。
     *
     * <p>回写失败只记录错误，不向调用方抛出：模型调用已经完成、费用已经产生，
     * 此时把请求伪装成失败既无法退款也会诱导用户重试。下一次预检仍会读取已有
     * 计数；监控应关注本方法的错误日志和计数偏低的风险。</p>
     *
     * @param userId     内部用户编号
     * @param totalTokens 本次模型输入与输出 token 合计
     */
    public void recordUsage(long userId, long totalTokens) {
        if (totalTokens <= 0L) {
            // 模型未返回用量时不计入，避免对未知用量凭空估算。
            return;
        }
        LocalDate today = LocalDate.now(quotaZone);
        Duration ttl = durationUntilNextMidnight();
        try {
            redis.executeScript(
                    INCREMENT_BOTH_SCRIPT,
                    List.of(userKey(today, userId), globalKey(today)),
                    String.valueOf(totalTokens),
                    String.valueOf(ttl.toMillis())
            );
        } catch (RuntimeException exception) {
            log.error("回写 AI token 配额失败，userTokens={}，计数可能偏低", totalTokens, exception);
        }
    }

    /**
     * 生成用户级配额 Key。
     *
     * @param date   自然日
     * @param userId 内部用户编号
     * @return Redis Key
     */
    static String userKey(LocalDate date, long userId) {
        return USER_KEY_PREFIX + date + ":" + userId;
    }

    /**
     * 生成全平台配额 Key。
     *
     * @param date 自然日
     * @return Redis Key
     */
    static String globalKey(LocalDate date) {
        return GLOBAL_KEY_PREFIX + date;
    }

    /**
     * 读取计数值；Key 不存在或为空串时按 0 处理。
     *
     * @param key Redis Key
     * @return 当前累计值
     */
    private long readCounter(String key) {
        String value = redis.getValue(key);
        if (value == null || value.isBlank()) {
            return 0L;
        }
        return Long.parseLong(value.trim());
    }

    /**
     * 计算距配额时区次日零点的时长，作为首次写入 Key 的 TTL。
     *
     * @return 正时长；极端时钟情况下至少保留 1 秒，避免 PEXPIRE 收到 0
     */
    private Duration durationUntilNextMidnight() {
        ZonedDateTime now = ZonedDateTime.now(quotaZone);
        ZonedDateTime nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(quotaZone);
        long millis = Duration.between(now, nextMidnight).toMillis();
        return Duration.ofMillis(Math.max(millis, 1_000L));
    }
}
