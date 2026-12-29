package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 管理端经营报表导出频次限制器。
 *
 * <p>按操作者内部用户主键在 Redis 中做固定时间窗口计数：首次导出时创建计数键并设置 TTL，
 * 后续自增不刷新 TTL，窗口到期自动清零。计数超过上限抛出 429 业务异常，阻止高频重复导出
 * 放大数据库与 CSV 生成压力；计数以服务端解析出的操作者 ID 为维度，不采信客户端参数。</p>
 *
 * <p>失败行为：Redis 不可用或计数结果无法确认时放行并记录告警。频次限制属于防滥用保护而非
 * 权限边界，报表本身仍受角色、数据范围与区间上限约束；若因缓存/计数基础设施故障阻断全部导出，
 * 会把运维问题扩大成业务不可用。计数键在窗口结束后自然过期，不需要额外清理任务。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Component
public class AdminReportExportGuard {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AdminReportExportGuard.class);

    /**
     * 导出计数键前缀，按操作者 ID 拼接。
     */
    static final String KEY_PREFIX = "statistics:report:export:rate:";

    /**
     * 统一 Redis 操作封装。
     */
    private final RedisOperationsService redis;

    /**
     * 频次限制开关；关闭后不做计数。
     */
    private final boolean enabled;

    /**
     * 单个时间窗口内允许的导出次数；小于等于 0 视为不限制。
     */
    private final int maxPerWindow;

    /**
     * 计数窗口长度（秒）；小于等于 0 视为不限制。
     */
    private final long windowSeconds;

    /**
     * 创建导出频次限制器。
     *
     * @param redis         Redis 操作封装
     * @param enabled       开关，默认 true
     * @param maxPerWindow  窗口内最大导出次数，默认 10
     * @param windowSeconds 窗口长度（秒），默认 600
     */
    public AdminReportExportGuard(RedisOperationsService redis,
                                  @Value("${statistics.report.export.enabled:true}") boolean enabled,
                                  @Value("${statistics.report.export.max-per-window:10}") int maxPerWindow,
                                  @Value("${statistics.report.export.window-seconds:600}") long windowSeconds) {
        this.redis = redis;
        this.enabled = enabled;
        this.maxPerWindow = maxPerWindow;
        this.windowSeconds = windowSeconds;
    }

    /**
     * 检查当前操作者是否仍可导出，并在允许时计入一次。
     *
     * @param operatorId 当前登录操作者内部用户主键
     * @throws BusinessException 操作者身份缺失返回 400；超过窗口上限返回 429
     */
    public void check(Long operatorId) {
        if (!enabled || maxPerWindow <= 0 || windowSeconds <= 0) {
            return;
        }
        if (operatorId == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "导出操作者身份缺失");
        }
        String key = KEY_PREFIX + operatorId;
        Long count;
        try {
            // 首次自增时由 Lua 原子设置过期时间，后续自增不续期，形成固定窗口计数。
            count = redis.increment(key, Duration.ofSeconds(windowSeconds));
        } catch (RuntimeException exception) {
            log.warn("导出频次计数 Redis 不可用，本次放行 operatorId={}", operatorId, exception);
            return;
        }
        if (count == null) {
            log.warn("导出频次计数结果无法确认，本次放行 operatorId={}", operatorId);
            return;
        }
        if (count > maxPerWindow) {
            throw new BusinessException(CommonErrorCode.TOO_MANY_REQUESTS, "导出过于频繁，请稍后再试");
        }
    }
}
