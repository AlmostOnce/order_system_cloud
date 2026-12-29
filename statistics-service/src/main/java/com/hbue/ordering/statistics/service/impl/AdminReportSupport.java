package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.StatisticsScopeResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理端报表共享支撑组件。
 *
 * <p>经营报表、菜品排行、概览、时段分布与导出共用同一套数据范围解析、区间校验、
 * 趋势粒度白名单与名称补全逻辑。抽到独立组件是为了避免各端点各写一份范围校验，
 * 导致某个端点放宽或漏掉 fail-closed 规则。</p>
 *
 * <p>数据范围事实仍只来自 {@link StatisticsScopeResolver}：平台范围返回 null 表示不限档口，
 * 餐厅范围展开为下属档口，档口范围只统计直接授权档口；范围无法确认时一律抛出 503，
 * 绝不把查询失败解释成空范围或全平台范围。</p>
 *
 * <p>区间上限按「是否被预聚合物化覆盖」分级：未覆盖或端点不在自然日零点时沿用实时扫描上限；
 * 区间完全落在已物化自然日范围内时放宽到预聚合上限（固定端点 1096 天、HOUR 31 天、DAY 366 天、
 * WEEK 1096 天、MONTH 3650 天、YEAR 7300 天），因为这类请求读取的是小体量预聚合行而不是事实明细。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Component
public class AdminReportSupport {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AdminReportSupport.class);

    /**
     * 未知趋势粒度时的兜底区间上限，与日粒度一致。
     */
    public static final int DEFAULT_MAX_RANGE_DAYS = 92;

    /**
     * 无趋势粒度端点的实时固定区间上限：菜品排行、时段分布与渠道分布一次扫描事件与明细，
     * 未覆盖预聚合时限制在一年内；预聚合覆盖后的放宽上限见 {@link #RELAXED_MAX_FIXED_RANGE_DAYS}。
     */
    public static final int MAX_FIXED_RANGE_DAYS = 366;

    /**
     * 各趋势粒度允许的最大自然日跨度；防止一次请求扫描过长历史。
     *
     * <p>上限按响应中趋势点的数量统筹：小时粒度 7 天（不超过 168 个点）、日粒度 92 天、
     * 周粒度 366 天、月粒度 1096 天、年粒度 3650 天。</p>
     */
    private static final Map<String, Integer> MAX_RANGE_DAYS_BY_BUCKET = Map.of(
            "HOUR", 7,
            "DAY", DEFAULT_MAX_RANGE_DAYS,
            "WEEK", 366,
            "MONTH", 1096,
            "YEAR", 3650
    );

    /**
     * 预聚合已覆盖时的固定区间上限：读取小体量预聚合行，放宽到三年（1096 天）。
     */
    public static final int RELAXED_MAX_FIXED_RANGE_DAYS = 1096;

    /**
     * 预聚合已覆盖且粒度未知时的兜底区间上限，与日粒度放宽上限一致。
     */
    public static final int RELAXED_DEFAULT_MAX_RANGE_DAYS = 366;

    /**
     * 预聚合已覆盖时各趋势粒度允许的最大自然日跨度。
     *
     * <p>上限按响应趋势点数量与预聚合行规模统筹：小时粒度 31 天（不超过 744 个点）、
     * 日粒度 366 天、周粒度 1096 天、月粒度 3650 天、年粒度 7300 天。</p>
     */
    private static final Map<String, Integer> RELAXED_MAX_RANGE_DAYS_BY_BUCKET = Map.of(
            "HOUR", 31,
            "DAY", RELAXED_DEFAULT_MAX_RANGE_DAYS,
            "WEEK", 1096,
            "MONTH", 3650,
            "YEAR", 7300
    );

    /**
     * 趋势粒度到 MySQL 日期格式的白名单映射。
     *
     * <p>客户端只能选择 HOUR/DAY/WEEK/MONTH/YEAR，SQL 使用的格式串只来自此映射，
     * 绝不拼接客户端原文。</p>
     */
    private static final Map<String, String> BUCKET_PATTERNS = Map.of(
            "HOUR", "%Y-%m-%d %H",
            "DAY", "%Y-%m-%d",
            "WEEK", "%x-W%v",
            "MONTH", "%Y-%m",
            "YEAR", "%Y"
    );

    /**
     * 名称批量补全的单批上限，与商品服务内部接口约定一致。
     */
    private static final int NAME_BATCH_SIZE = 100;

    /**
     * 操作者档口范围解析器。
     */
    private final StatisticsScopeResolver scopeResolver;

    /**
     * 商品服务档口与餐厅内部客户端，用于名称补全与食堂归组。
     */
    private final WindowInternalClient windows;

    /**
     * 预聚合物化覆盖判断，用于在已覆盖区间上放宽报表跨度上限。
     */
    private final StatisticsPreAggregationService aggregation;

    /**
     * 服务间共享内部令牌。
     */
    private final String internalToken;

    /**
     * 注入范围解析器、商品服务客户端、预聚合覆盖服务与内部令牌。
     *
     * @param scopeResolver 操作者档口范围解析器
     * @param windows       商品服务内部客户端
     * @param aggregation   预聚合物化覆盖判断
     * @param internalToken 服务间共享内部令牌
     */
    public AdminReportSupport(StatisticsScopeResolver scopeResolver,
                              WindowInternalClient windows,
                              StatisticsPreAggregationService aggregation,
                              @Value("${internal.scope.token}") String internalToken) {
        this.scopeResolver = scopeResolver;
        this.windows = windows;
        this.aggregation = aggregation;
        this.internalToken = internalToken;
    }

    /**
     * 解析本次报表请求的实际统计范围。
     *
     * <p>先按操作者解析授权档口，再应用单档口参数（必须落在授权范围内），最后按食堂
     * 参数收窄。按食堂筛选时档口到食堂映射承担安全边界，远程不可用必须失败关闭。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID
     * @param restaurantId 可选食堂 ID
     * @return 解析后的范围上下文
     * @throws BusinessException 档口越界返回 404；食堂映射不可用返回 503；食堂不在范围内返回 404
     */
    public ResolvedScope resolveScope(Long operatorId, Long windowId, Long restaurantId) {
        List<Long> scopeWindowIds = scopeResolver.resolveWindowIds(operatorId);
        Long requestedWindowId = null;
        // 先应用单个档口参数：指定档口时必须落在操作者范围内。
        List<Long> effectiveWindowIds = scopeWindowIds;
        if (windowId != null) {
            if (windowId <= 0 || (scopeWindowIds != null && !scopeWindowIds.contains(windowId))) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "档口不存在或不在数据范围内");
            }
            requestedWindowId = windowId;
            effectiveWindowIds = List.of(windowId);
        }
        // 档口→食堂映射同时用于食堂筛选与响应归组。按食堂筛选时映射不可用必须失败关闭。
        Map<Long, Long> windowRestaurants = loadWindowRestaurants(effectiveWindowIds, restaurantId != null);
        List<Long> queryWindowIds = resolveQueryWindowIds(effectiveWindowIds, windowRestaurants, restaurantId);
        return new ResolvedScope(queryWindowIds, windowRestaurants, requestedWindowId);
    }

    /**
     * 解析食堂筛选后的档口集合。
     *
     * <p>平台范围没有档口列表时，以映射中的全部档口作为候选再按食堂过滤；食堂没有落在
     * 操作者范围内的档口时按不存在处理，不泄露其他范围的信息。</p>
     *
     * @param effectiveWindowIds 操作者范围或指定档口
     * @param windowRestaurants  档口到食堂的映射
     * @param restaurantId       可选食堂 ID
     * @return 实际参与聚合的档口集合；null 表示全平台不限档口
     */
    private List<Long> resolveQueryWindowIds(List<Long> effectiveWindowIds, Map<Long, Long> windowRestaurants,
                                             Long restaurantId) {
        if (restaurantId == null) {
            return effectiveWindowIds;
        }
        if (restaurantId <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "食堂编号无效");
        }
        List<Long> candidates = effectiveWindowIds == null
                ? new ArrayList<>(windowRestaurants.keySet())
                : effectiveWindowIds;
        List<Long> filtered = candidates.stream()
                .filter(id -> restaurantId.equals(windowRestaurants.get(id)))
                .distinct()
                .toList();
        if (filtered.isEmpty()) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "食堂不存在或不在数据范围内");
        }
        return filtered;
    }

    /**
     * 读取档口到食堂的映射，用于食堂筛选与响应归组。
     *
     * <p>按食堂筛选时映射是安全边界：远程不可用或响应缺失必须抛 503，不能退化成“全部食堂”。
     * 仅用于展示归组时允许降级为空映射，页面会把档口归到“未归属食堂”，但金额与订单数仍然准确。</p>
     *
     * @param windowIds 需查询的档口集合；null 表示全平台全部档口
     * @param required  映射是否承担筛选职责
     * @return 档口 ID 到食堂 ID 的映射
     */
    public Map<Long, Long> loadWindowRestaurants(List<Long> windowIds, boolean required) {
        try {
            ApiResponse<Map<Long, Long>> response = windows.getWindowRestaurantIds(windowIds, internalToken);
            if (response != null && CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                return response.getData() == null ? new HashMap<>() : new HashMap<>(response.getData());
            }
        } catch (RuntimeException exception) {
            if (required) {
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用，无法按食堂统计");
            }
        }
        if (required) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用，无法按食堂统计");
        }
        return new HashMap<>();
    }

    /**
     * 归一化趋势粒度；缺省按 DAY。
     *
     * @param bucket 客户端粒度
     * @return 大写的粒度标识
     */
    public String normalizeBucket(String bucket) {
        return bucket == null || bucket.isBlank() ? "DAY" : bucket.trim().toUpperCase();
    }

    /**
     * 校验并返回趋势日期格式。
     *
     * @param bucketKey 已归一化的粒度
     * @return MySQL DATE_FORMAT 白名单格式
     */
    public String trendPattern(String bucketKey) {
        String pattern = BUCKET_PATTERNS.get(bucketKey);
        if (pattern == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST,
                    "趋势粒度只支持 HOUR、DAY、WEEK、MONTH、YEAR");
        }
        return pattern;
    }

    /**
     * 校验操作者与时间区间（按趋势粒度分级限制跨度）。
     *
     * <p>区间被预聚合物化覆盖时采用放宽上限，否则沿用实时扫描上限；覆盖判断失败
     * （如元数据查询异常）时按未覆盖处理，保持严格上限而不是冒险放行长区间扫描。</p>
     *
     * @param operatorId 操作者 ID
     * @param bucketKey  已归一化的趋势粒度
     * @param from       起点（含）
     * @param to         终点（不含）
     */
    public void requireValidRange(Long operatorId, String bucketKey, LocalDateTime from, LocalDateTime to) {
        if (operatorId == null || from == null || to == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表时间区间不正确");
        }
        if (!to.isAfter(from)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表结束时间必须晚于开始时间");
        }
        boolean covered = covered(from, to);
        int maxDays = covered
                ? RELAXED_MAX_RANGE_DAYS_BY_BUCKET.getOrDefault(bucketKey, RELAXED_DEFAULT_MAX_RANGE_DAYS)
                : MAX_RANGE_DAYS_BY_BUCKET.getOrDefault(bucketKey, DEFAULT_MAX_RANGE_DAYS);
        if (Duration.between(from, to).toDays() > maxDays) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST,
                    "报表区间不能超过 " + maxDays + " 天（" + bucketKey + " 粒度）");
        }
    }

    /**
     * 校验固定上限的时间区间，用于没有趋势粒度的管理端统计端点。
     *
     * <p>传入默认固定上限且区间被预聚合覆盖时放宽到 {@link #RELAXED_MAX_FIXED_RANGE_DAYS}；
     * 调用方显式传入其他上限时保持原值，避免误放宽有特殊限制的端点。</p>
     *
     * @param operatorId 操作者 ID
     * @param from       起点（含）
     * @param to         终点（不含）
     * @param maxDays    最大自然日跨度
     */
    public void requireFixedRange(Long operatorId, LocalDateTime from, LocalDateTime to, int maxDays) {
        if (operatorId == null || from == null || to == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表时间区间不正确");
        }
        if (!to.isAfter(from)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表结束时间必须晚于开始时间");
        }
        int effectiveMax = maxDays;
        if (maxDays == MAX_FIXED_RANGE_DAYS && covered(from, to)) {
            effectiveMax = RELAXED_MAX_FIXED_RANGE_DAYS;
        }
        if (Duration.between(from, to).toDays() > effectiveMax) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表区间不能超过 " + effectiveMax + " 天");
        }
    }

    /**
     * 判断区间是否被预聚合物化覆盖；覆盖服务异常时按未覆盖处理。
     *
     * <p>覆盖判断只影响区间上限与查询路径选择，本身失败不应让报表不可用：回退实时明细
     * 并沿用严格上限即可，因此这里捕获异常并记录告警。</p>
     *
     * @param from 区间起点
     * @param to   区间终点
     * @return true 表示可走预聚合
     */
    private boolean covered(LocalDateTime from, LocalDateTime to) {
        try {
            return aggregation.isCovered(from, to);
        } catch (RuntimeException exception) {
            log.warn("预聚合覆盖判断失败，按未覆盖处理", exception);
            return false;
        }
    }

    /**
     * 生成数据范围指纹，供管理端报表短时缓存作为键的一部分。
     *
     * <p>指纹包含指定档口、实际参与聚合的档口集合（排序后）与档口到食堂的映射（按档口主键排序），
     * 保证不同操作者范围、不同食堂筛选不会共用同一缓存条目；任何集合顺序差异都不会改变指纹。</p>
     *
     * @param scope 已解析的数据范围
     * @return 稳定的范围指纹字符串
     */
    public static String scopeFingerprint(ResolvedScope scope) {
        if (scope == null) {
            return "NONE";
        }
        StringBuilder builder = new StringBuilder();
        builder.append("w=").append(scope.requestedWindowId() == null ? "-" : scope.requestedWindowId());
        builder.append(";q=");
        if (scope.queryWindowIds() == null) {
            builder.append("ALL");
        } else {
            List<Long> sortedWindows = new ArrayList<>(scope.queryWindowIds());
            Collections.sort(sortedWindows);
            for (Long windowId : sortedWindows) {
                builder.append(windowId).append(',');
            }
        }
        builder.append(";r=");
        Map<Long, Long> mapping = scope.windowRestaurants();
        if (mapping != null) {
            List<Long> keys = new ArrayList<>(mapping.keySet());
            Collections.sort(keys);
            for (Long key : keys) {
                builder.append(key).append('=').append(mapping.get(key)).append(',');
            }
        }
        return builder.toString();
    }

    /**
     * 批量补全档口名称。
     *
     * <p>名称属于展示字段：商品服务不可用时只记录日志并返回空映射，不影响金额与份数；
     * 前端会回落展示档口编号。</p>
     *
     * @param windowIds 档口 ID 列表
     * @return 档口 ID 到名称的映射
     */
    public Map<Long, String> loadWindowNames(List<Long> windowIds) {
        Map<Long, String> names = new HashMap<>();
        if (windowIds == null || windowIds.isEmpty()) {
            return names;
        }
        List<Long> ids = windowIds.stream().filter(id -> id != null && id > 0).distinct().toList();
        for (int start = 0; start < ids.size(); start += NAME_BATCH_SIZE) {
            List<Long> batch = ids.subList(start, Math.min(start + NAME_BATCH_SIZE, ids.size()));
            try {
                ApiResponse<Map<Long, String>> response = windows.getWindowNames(batch, internalToken);
                if (response != null && CommonErrorCode.SUCCESS.code().equals(response.getCode()) && response.getData() != null) {
                    for (Long id : batch) {
                        String name = response.getData().get(id);
                        if (name != null && !name.isBlank()) names.put(id, name);
                    }
                }
            } catch (RuntimeException exception) {
                log.warn("经营报表档口名称暂时不可用", exception);
            }
        }
        return names;
    }

    /**
     * 批量补全食堂名称。
     *
     * <p>与档口名称同样属于展示字段：远程失败只记录日志并返回空映射，前端回落展示编号，
     * 不影响任何聚合数值。只查询正数主键，避免把非法 ID 传给商品服务。</p>
     *
     * @param restaurantIds 食堂 ID 列表
     * @return 食堂 ID 到名称的映射
     */
    public Map<Long, String> loadRestaurantNames(List<Long> restaurantIds) {
        Map<Long, String> names = new HashMap<>();
        if (restaurantIds == null || restaurantIds.isEmpty()) {
            return names;
        }
        List<Long> ids = restaurantIds.stream().filter(id -> id != null && id > 0).distinct().toList();
        for (int start = 0; start < ids.size(); start += NAME_BATCH_SIZE) {
            List<Long> batch = ids.subList(start, Math.min(start + NAME_BATCH_SIZE, ids.size()));
            try {
                ApiResponse<Map<Long, String>> response = windows.getRestaurantNames(batch, internalToken);
                if (response != null && CommonErrorCode.SUCCESS.code().equals(response.getCode()) && response.getData() != null) {
                    for (Long id : batch) {
                        String name = response.getData().get(id);
                        if (name != null && !name.isBlank()) names.put(id, name);
                    }
                }
            } catch (RuntimeException exception) {
                log.warn("经营报表食堂名称暂时不可用", exception);
            }
        }
        return names;
    }

    /**
     * 金额零值，统一保留两位小数。
     *
     * @return 0.00
     */
    public static BigDecimal zeroAmount() {
        return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 计算客单价：金额除以订单数并保留两位小数；无订单时返回 0.00。
     *
     * @param amount 金额合计
     * @param orders 订单数
     * @return 客单价
     */
    public static BigDecimal averageOrderAmount(BigDecimal amount, long orders) {
        if (orders <= 0) {
            return zeroAmount();
        }
        BigDecimal safeAmount = amount == null ? BigDecimal.ZERO : amount;
        return safeAmount.divide(BigDecimal.valueOf(orders), 2, RoundingMode.HALF_UP);
    }

    /**
     * 范围解析结果。
     *
     * @param queryWindowIds    实际参与聚合的档口；null 表示全平台不限档口
     * @param windowRestaurants 档口 ID 到食堂 ID 的映射，用于食堂筛选与响应归组
     * @param requestedWindowId 请求指定的单档口 ID；未指定时为 null
     */
    public record ResolvedScope(List<Long> queryWindowIds, Map<Long, Long> windowRestaurants,
                                Long requestedWindowId) {
    }
}
