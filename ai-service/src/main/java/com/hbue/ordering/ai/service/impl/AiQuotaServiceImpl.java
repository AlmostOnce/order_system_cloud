package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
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
 * AI token 配额实现（场景维度 + Lua 原子预留）。
 *
 * <p><b>为什么用 Lua</b>：三个计数必须「一起判断、一起增加」，分三次 Redis 命令时
 * 中间状态会被其它实例读到，导致两个请求都通过检查而合计超额。脚本在 Redis 单线程
 * 内完成读取、比较与累加，是这一约束的最小实现。</p>
 *
 * <p><b>自然日与 TTL</b>：Key 带自然日序号，首次写入时通过脚本设置到次日零点的 TTL，
 * 跨天自动重置，无需定时清理。校正阶段若发现某个 Key 已过期（跨天时正在执行的请求），
 * 直接跳过该 Key，避免把昨天的用量错误地记到今天。</p>
 *
 * <p><b>兼容性</b>：旧版本只写用户级与全局级 Key，本版本增加的场景 Key 是新键，
 * 历史计数保留到当日 TTL 到期即可，不需要迁移 Redis 数据。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiQuotaServiceImpl implements AiQuotaService {

    /**
     * 日志对象。只记录用户编号、场景、差额与异常类型，不记录 Prompt 或回答正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiQuotaServiceImpl.class);

    /**
     * 用户级配额 Key 前缀，后接自然日与内部用户编号。
     */
    private static final String USER_KEY_PREFIX = "ai:quota:user:";

    /**
     * 全平台配额 Key 前缀，后接自然日。
     */
    private static final String GLOBAL_KEY_PREFIX = "ai:quota:global:";

    /**
     * 原子预留脚本。
     *
     * <p>KEYS 依次为场景、用户、全局计数；ARGV 依次为预留量、场景上限、用户上限、
     * 全局上限、TTL 毫秒数。返回 1 表示预留成功，-1/-2/-3 分别表示场景、用户、
     * 全局超限（此时不累加任何计数）。TTL 仅在 Key 尚无过期时间时补设，避免每次调用
     * 都延长过期时间导致计数跨天不重置。</p>
     */
    private static final DefaultRedisScript<Long> RESERVE_SCRIPT = new DefaultRedisScript<>(
            "local sceneUsed = tonumber(redis.call('GET', KEYS[1]) or '0'); "
                    + "local userUsed = tonumber(redis.call('GET', KEYS[2]) or '0'); "
                    + "local globalUsed = tonumber(redis.call('GET', KEYS[3]) or '0'); "
                    + "local reserve = tonumber(ARGV[1]); "
                    + "if sceneUsed + reserve > tonumber(ARGV[2]) then return -1 end; "
                    + "if userUsed + reserve > tonumber(ARGV[3]) then return -2 end; "
                    + "if globalUsed + reserve > tonumber(ARGV[4]) then return -3 end; "
                    + "redis.call('INCRBY', KEYS[1], reserve); "
                    + "redis.call('INCRBY', KEYS[2], reserve); "
                    + "redis.call('INCRBY', KEYS[3], reserve); "
                    + "local ttl = tonumber(ARGV[5]); "
                    + "for i = 1, 3 do "
                    + "if redis.call('TTL', KEYS[i]) < 0 then redis.call('PEXPIRE', KEYS[i], ttl) end; "
                    + "end; "
                    + "return 1;",
            Long.class
    );

    /**
     * 原子校正脚本：对仍存在的计数按差额调整，返回实际调整的 Key 数。
     *
     * <p>差额为负（退回预留）时只对存在的 Key 执行 INCRBY，避免跨天时把负数写进
     * 新一天的 Key；差额为正（实际用量超过预留）时同样只调整存在项，新一天的额度
     * 不承担昨天的超支。</p>
     */
    private static final DefaultRedisScript<Long> ADJUST_SCRIPT = new DefaultRedisScript<>(
            "local delta = tonumber(ARGV[1]); "
                    + "local adjusted = 0; "
                    + "if delta == 0 then return adjusted end; "
                    + "for i = 1, 3 do "
                    + "if redis.call('EXISTS', KEYS[i]) == 1 then "
                    + "redis.call('INCRBY', KEYS[i], delta); "
                    + "adjusted = adjusted + 1; "
                    + "end; "
                    + "end; "
                    + "return adjusted;",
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
     * 运行指标：记录配额拒绝的维度，便于告警区分「用户额度用完」与「平台预算用完」。
     */
    private final AiMetrics metrics;

    /**
     * 计算配额自然日边界所用的时区。
     */
    private final ZoneId quotaZone;

    /**
     * 创建配额实现。
     *
     * @param redis      Redis 基础操作组件
     * @param properties AI 业务参数配置
     * @param metrics    运行指标
     */
    public AiQuotaServiceImpl(RedisOperationsService redis, AiProperties properties, AiMetrics metrics) {
        this.redis = redis;
        this.properties = properties;
        this.metrics = metrics;
        this.quotaZone = ZoneId.of(properties.getQuota().getZone());
    }

    /**
     * 在调用模型前原子预留一次请求的估算 token，可指定场景每日上限。
     *
     * <p>三个上限按「场景 → 用户 → 全局」顺序判断：场景维度最先触发时说明用户总量
     * 还有余量，但仍不应继续消耗该场景额度，因此返回专用错误码让调用方区分。</p>
     *
     * @param userId           内部用户编号
     * @param sceneCode        场景编码；为空按 unknown 记录，不影响计数
     * @param sceneDailyTokens 场景每日上限覆盖值；为空或非正数时沿用全局配置
     * @return 预留凭据，调用方必须在成功结算或失败时释放
     * @throws BusinessException 场景/用户/全局额度不足，或配额存储不可用时抛出
     */
    @Override
    public QuotaReservation reserve(long userId, String sceneCode, Long sceneDailyTokens) {
        String scene = sceneCode == null || sceneCode.isBlank() ? "unknown" : sceneCode;
        LocalDate today = LocalDate.now(quotaZone);
        long reserveTokens = properties.getQuota().getReservationTokens();
        long sceneLimit = sceneDailyTokens != null && sceneDailyTokens > 0
                ? sceneDailyTokens : properties.getQuota().getSceneDailyTokens();
        Duration ttl = durationUntilNextMidnight();
        try {
            Long result = redis.executeScript(
                    RESERVE_SCRIPT,
                    List.of(sceneKey(today, userId, scene), userKey(today, userId), globalKey(today)),
                    String.valueOf(reserveTokens),
                    String.valueOf(sceneLimit),
                    String.valueOf(properties.getQuota().getUserDailyTokens()),
                    String.valueOf(properties.getQuota().getGlobalDailyTokens()),
                    String.valueOf(ttl.toMillis())
            );
            if (result == null) {
                // 脚本无返回值说明连接或序列化异常，按「无法确认成本上限」失败关闭。
                throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
            }
            if (result == -1L) {
                metrics.quotaRejected("scene");
                throw new BusinessException(AiErrorCode.SCENE_QUOTA_EXCEEDED);
            }
            if (result == -2L) {
                metrics.quotaRejected("user");
                throw new BusinessException(AiErrorCode.USER_QUOTA_EXCEEDED);
            }
            if (result == -3L) {
                metrics.quotaRejected("global");
                throw new BusinessException(AiErrorCode.GLOBAL_QUOTA_EXCEEDED);
            }
            if (result != 1L) {
                // 未知返回码属于实现与脚本不一致，不能当作成功放行。
                log.error("AI 配额预留脚本返回未知结果：{}", result);
                throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
            }
            return new QuotaReservation(userId, scene, today, reserveTokens);
        } catch (BusinessException exception) {
            // 额度不足或未知返回码是预期业务结果，不能被当成 Redis 故障再包一层。
            throw exception;
        } catch (RuntimeException exception) {
            log.error("AI 配额预留失败，已拒绝本次模型调用，user={}, scene={}", userId, scene, exception);
            metrics.quotaRejected("unavailable");
            throw new BusinessException(AiErrorCode.QUOTA_UNAVAILABLE);
        }
    }

    /**
     * 模型返回后按实际用量校正预留。
     *
     * <p>校正失败只记日志：模型已经调用、费用已经产生，把请求改判为失败既无法退款
     * 也会诱导用户重试。校正差额可能为负（实际少于预留），脚本会按存在性逐个调整。</p>
     *
     * @param reservation  预留凭据；为空时直接返回
     * @param actualTokens 模型返回的实际 token 合计；负数按 0 处理
     */
    @Override
    public void settle(QuotaReservation reservation, long actualTokens) {
        if (reservation == null) {
            return;
        }
        long actual = Math.max(actualTokens, 0L);
        adjust(reservation, actual - reservation.reservedTokens(), "校正");
    }

    /**
     * 释放预留（模型调用失败或流程提前终止时使用）。
     *
     * @param reservation 预留凭据；为空时直接返回
     */
    @Override
    public void release(QuotaReservation reservation) {
        if (reservation == null) {
            return;
        }
        adjust(reservation, -reservation.reservedTokens(), "释放预留");
    }

    /**
     * 按差额调整三个计数。
     *
     * <p>使用预留时记录的自然日 Key，而不是重新取当前日期：跨天执行的请求其预留
     * 属于前一天，校正也必须落在前一天，否则会把昨天的用量算进今天的额度。</p>
     *
     * @param reservation 预留凭据
     * @param delta       差额；正数补扣、负数退回
     * @param action      日志动作名，用于区分结算与释放
     */
    private void adjust(QuotaReservation reservation, long delta, String action) {
        if (delta == 0L) {
            return;
        }
        List<String> keys = List.of(
                sceneKey(reservation.date(), reservation.userId(), reservation.sceneCode()),
                userKey(reservation.date(), reservation.userId()),
                globalKey(reservation.date()));
        try {
            redis.executeScript(ADJUST_SCRIPT, keys, String.valueOf(delta));
        } catch (RuntimeException exception) {
            log.error("{} AI token 配额失败，计数可能偏差，user={}, scene={}, delta={}",
                    action, reservation.userId(), reservation.sceneCode(), delta, exception);
        }
    }

    /**
     * 生成用户 + 场景级配额 Key。
     *
     * @param date      自然日
     * @param userId    内部用户编号
     * @param sceneCode 场景编码
     * @return Redis Key
     */
    private static String sceneKey(LocalDate date, long userId, String sceneCode) {
        return USER_KEY_PREFIX + date + ":" + userId + ":scene:" + sceneCode;
    }

    /**
     * 生成用户级配额 Key。
     *
     * @param date   自然日
     * @param userId 内部用户编号
     * @return Redis Key
     */
    private static String userKey(LocalDate date, long userId) {
        return USER_KEY_PREFIX + date + ":" + userId;
    }

    /**
     * 生成全平台配额 Key。
     *
     * @param date 自然日
     * @return Redis Key
     */
    private static String globalKey(LocalDate date) {
        return GLOBAL_KEY_PREFIX + date;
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
