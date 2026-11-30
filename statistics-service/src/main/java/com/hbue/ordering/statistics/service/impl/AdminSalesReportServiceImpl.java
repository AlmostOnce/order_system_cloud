package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.client.WindowInternalClient;
import com.hbue.ordering.statistics.mapper.AdminSalesReportMapper;
import com.hbue.ordering.statistics.model.SalesTrendPointDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;
import com.hbue.ordering.statistics.service.AdminSalesReportService;
import com.hbue.ordering.statistics.service.StatisticsScopeResolver;
import com.hbue.ordering.statistics.vo.AdminSalesComparisonVO;
import com.hbue.ordering.statistics.vo.AdminSalesReportVO;
import com.hbue.ordering.statistics.vo.AdminSalesWindowVO;
import com.hbue.ordering.statistics.vo.SalesTrendPointVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理端经营报表业务实现。
 *
 * <p>数据范围由 {@link StatisticsScopeResolver} 解析：全平台范围不加档口过滤；餐厅范围通过
 * 商品服务展开为下属档口；档口范围只统计直接授权的档口。范围为空时直接返回全零报表，
 * 不执行可能昂贵的聚合查询。</p>
 *
 * <p>本类只读取统计库事实，不再访问订单库；金额与份数分两条聚合查询执行，避免事件头与
 * 明细连接后金额被重复累计。退款不冲减销售额与份数。</p>
 *
 * <p>对比口径（环比 / 同比）由服务端在同一个响应里补齐：基期区间从主区间平移而来，
 * 复用同一套聚合与同一档口范围，因此前端拿到的「本期 / 上期 / 去年同期」口径完全一致，
 * 不需要再发多次请求拼接。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
@Service
public class AdminSalesReportServiceImpl implements AdminSalesReportService {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AdminSalesReportServiceImpl.class);

    /**
     * 未知粒度时的兜底区间上限，与日粒度一致。
     */
    private static final int DEFAULT_MAX_RANGE_DAYS = 92;

    /**
     * 各趋势粒度允许的最大自然日跨度；防止一次请求扫描过长历史。
     *
     * <p>上限按响应中趋势点的数量统筹，而不是一刀切：小时粒度 7 天（不超过 168 个点）、
     * 日粒度 92 天（92 个点）、周粒度 366 天（53 个点）、月粒度 1096 天（36 个点）、
     * 年粒度 3650 天（10 个点）。经营统计页的日、周、月、季度、年五种视图因此都是单次请求，
     * 既不必由前端拆段再合并，也不会出现一次请求返回上千个点。</p>
     */
    private static final Map<String, Integer> MAX_RANGE_DAYS_BY_BUCKET = Map.of(
            "HOUR", 7,
            "DAY", DEFAULT_MAX_RANGE_DAYS,
            "WEEK", 366,
            "MONTH", 1096,
            "YEAR", 3650
    );

    /**
     * 名称批量补全的单批上限，与商品服务内部接口约定一致。
     */
    private static final int NAME_BATCH_SIZE = 100;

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
     * 支持的对比口径。
     */
    private static final Set<String> COMPARE_LABELS = Set.of("PREVIOUS", "YEAR");

    /**
     * 报表聚合数据访问对象。
     */
    private final AdminSalesReportMapper reportMapper;

    /**
     * 操作者档口范围解析器。
     */
    private final StatisticsScopeResolver scopeResolver;

    /**
     * 商品服务档口内部客户端，用于批量补全档口名称。
     */
    private final WindowInternalClient windows;

    /**
     * 服务间共享内部令牌。
     */
    private final String internalToken;

    /**
     * 注入报表 Mapper、范围解析器与档口名称客户端。
     *
     * @param reportMapper  报表聚合数据访问对象
     * @param scopeResolver 操作者档口范围解析器
     * @param windows       商品服务档口内部客户端
     * @param internalToken 服务间共享内部令牌
     */
    public AdminSalesReportServiceImpl(AdminSalesReportMapper reportMapper,
                                       StatisticsScopeResolver scopeResolver,
                                       WindowInternalClient windows,
                                       @Value("${internal.scope.token}") String internalToken) {
        this.reportMapper = reportMapper;
        this.scopeResolver = scopeResolver;
        this.windows = windows;
        this.internalToken = internalToken;
    }

    /**
     * 汇总指定时间区间、数据范围与趋势粒度的经营数据。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param bucket       趋势粒度 HOUR/DAY/WEEK/MONTH/YEAR
     * @param compare      对比口径 PREVIOUS/YEAR/BOTH；空表示不返回对比
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 汇总值、分档口明细、趋势点与对比基期
     */
    @Override
    public AdminSalesReportVO summarize(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                                       LocalDateTime from, LocalDateTime to) {
        String bucketKey = normalizeBucket(bucket);
        String pattern = trendPattern(bucketKey);
        requireValidRange(operatorId, bucketKey, from, to);
        List<ComparisonSpec> specs = comparisonSpecs(compare, from, to);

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

        Aggregate base = aggregate(queryWindowIds, windowRestaurants, from, to, pattern);

        // 对比基期与主报表同口径、同范围，只是换成平移后的区间。
        List<AdminSalesComparisonVO> comparisons = new ArrayList<>(specs.size());
        for (ComparisonSpec spec : specs) {
            requireValidRange(operatorId, bucketKey, spec.from(), spec.to());
            Aggregate part = aggregate(queryWindowIds, windowRestaurants, spec.from(), spec.to(), pattern);
            comparisons.add(new AdminSalesComparisonVO(spec.label(), part.from(), part.to(), part.orderCount(),
                    part.grossAmount(), part.averageOrderAmount(), part.paidQuantity(),
                    part.windows(), part.trend()));
        }

        return new AdminSalesReportVO(base.from(), base.to(), requestedWindowId, base.orderCount(),
                base.grossAmount(), base.averageOrderAmount(), base.paidQuantity(),
                base.windows(), base.trend(), comparisons);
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
     * 聚合一个区间：档口明细、汇总值与趋势。
     *
     * @param queryWindowIds   参与聚合的档口；null 表示全平台
     * @param windowRestaurants 档口到食堂的映射，用于响应归组
     * @param from             区间起点（含）
     * @param to               区间终点（不含）
     * @param pattern          趋势日期格式白名单
     * @return 该区间的聚合结果；无数据时返回零值
     */
    private Aggregate aggregate(List<Long> queryWindowIds, Map<Long, Long> windowRestaurants,
                                LocalDateTime from, LocalDateTime to, String pattern) {
        if (queryWindowIds != null && queryWindowIds.isEmpty()) {
            return Aggregate.empty(from, to);
        }
        List<WindowSalesAggregate> moneyRows = reportMapper.selectSalesByWindow(from, to, queryWindowIds);
        if (moneyRows == null || moneyRows.isEmpty()) {
            return Aggregate.empty(from, to);
        }

        Map<Long, Long> quantityByWindow = loadQuantityByWindow(from, to, queryWindowIds);
        // 名称失败不影响金额与份数，前端按编号兜底展示。
        Map<Long, String> names = loadWindowNames(moneyRows.stream()
                .map(WindowSalesAggregate::getWindowId)
                .toList());

        List<AdminSalesWindowVO> windowRows = new ArrayList<>(moneyRows.size());
        long totalOrders = 0L;
        long totalQuantity = 0L;
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (WindowSalesAggregate row : moneyRows) {
            long orders = row.getOrderCount() == null ? 0L : row.getOrderCount();
            BigDecimal amount = row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount();
            long quantity = quantityByWindow.getOrDefault(row.getWindowId(), 0L);
            totalOrders += orders;
            totalAmount = totalAmount.add(amount);
            totalQuantity += quantity;
            windowRows.add(new AdminSalesWindowVO(row.getWindowId(), windowRestaurants.get(row.getWindowId()),
                    names.get(row.getWindowId()), orders, amount, quantity));
        }

        BigDecimal average = totalOrders == 0
                ? zeroAmount()
                : totalAmount.divide(BigDecimal.valueOf(totalOrders), 2, RoundingMode.HALF_UP);
        return new Aggregate(from, to, totalOrders, totalAmount, average, totalQuantity,
                windowRows, loadTrend(from, to, queryWindowIds, pattern));
    }

    /**
     * 计算并校验对比基期区间。
     *
     * <p>{@code PREVIOUS} 取与主区间等长的上一个周期（如本月 1–15 日对应上月 1–15 日），
     * {@code YEAR} 取去年同期；两者都由主区间平移得到，长度天然一致，可直接比较。</p>
     *
     * @param compare 对比口径原文
     * @param from    主区间起点
     * @param to      主区间终点
     * @return 按请求顺序排列的基期描述
     */
    private List<ComparisonSpec> comparisonSpecs(String compare, LocalDateTime from, LocalDateTime to) {
        Set<String> labels = parseCompare(compare);
        if (labels.isEmpty()) {
            return List.of();
        }
        List<ComparisonSpec> specs = new ArrayList<>(labels.size());
        if (labels.contains("PREVIOUS")) {
            Duration span = Duration.between(from, to);
            specs.add(new ComparisonSpec("PREVIOUS", from.minus(span), from));
        }
        if (labels.contains("YEAR")) {
            specs.add(new ComparisonSpec("YEAR", from.minusYears(1), to.minusYears(1)));
        }
        return specs;
    }

    /**
     * 解析对比口径。
     *
     * @param compare 形如 {@code BOTH} 或 {@code PREVIOUS,YEAR}
     * @return 去重后的口径集合
     */
    private Set<String> parseCompare(String compare) {
        if (compare == null || compare.isBlank()) {
            return Set.of();
        }
        Set<String> labels = new LinkedHashSet<>();
        for (String raw : compare.split(",")) {
            String key = raw.trim().toUpperCase();
            if (key.isEmpty() || "NONE".equals(key)) {
                continue;
            }
            if ("BOTH".equals(key) || "ALL".equals(key)) {
                labels.add("PREVIOUS");
                labels.add("YEAR");
                continue;
            }
            if (!COMPARE_LABELS.contains(key)) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "对比口径只支持 PREVIOUS、YEAR、BOTH");
            }
            labels.add(key);
        }
        return labels;
    }

    /**
     * 读取按时间粒度拆分的流水趋势。
     *
     * @param from        区间起点
     * @param to          区间终点
     * @param windowIds   档口集合；null 表示全平台
     * @param pattern     日期格式白名单
     * @return 按时间升序的趋势点
     */
    private List<SalesTrendPointVO> loadTrend(LocalDateTime from, LocalDateTime to, List<Long> windowIds, String pattern) {
        List<SalesTrendPointDO> rows = reportMapper.selectSalesTrend(from, to, windowIds, pattern);
        List<SalesTrendPointVO> trend = new ArrayList<>();
        if (rows == null) {
            return trend;
        }
        for (SalesTrendPointDO row : rows) {
            trend.add(new SalesTrendPointVO(row.getPeriod(),
                    row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount(),
                    row.getOrderCount() == null ? 0L : row.getOrderCount()));
        }
        return trend;
    }

    /**
     * 归一化趋势粒度；缺省按 DAY。
     *
     * @param bucket 客户端粒度
     * @return 大写的粒度标识
     */
    private String normalizeBucket(String bucket) {
        return bucket == null || bucket.isBlank() ? "DAY" : bucket.trim().toUpperCase();
    }

    /**
     * 校验并返回趋势日期格式。
     *
     * @param bucketKey 已归一化的粒度
     * @return MySQL DATE_FORMAT 白名单格式
     */
    private String trendPattern(String bucketKey) {
        String pattern = BUCKET_PATTERNS.get(bucketKey);
        if (pattern == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST,
                    "趋势粒度只支持 HOUR、DAY、WEEK、MONTH、YEAR");
        }
        return pattern;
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
    private Map<Long, Long> loadWindowRestaurants(List<Long> windowIds, boolean required) {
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
     * 校验操作者与时间区间。
     *
     * <p>跨度上限随趋势粒度变化：粒度越粗，同样天数产生的趋势点越少，允许的区间就越长。
     * 这样日、周、月、季度、年五种视图都能一次请求完成，同时保证单次响应的点数可控。</p>
     *
     * @param operatorId 操作者 ID
     * @param bucketKey  已归一化的趋势粒度
     * @param from       起点
     * @param to         终点
     */
    private void requireValidRange(Long operatorId, String bucketKey, LocalDateTime from, LocalDateTime to) {
        if (operatorId == null || from == null || to == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表时间区间不正确");
        }
        if (!to.isAfter(from)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "报表结束时间必须晚于开始时间");
        }
        int maxDays = MAX_RANGE_DAYS_BY_BUCKET.getOrDefault(bucketKey, DEFAULT_MAX_RANGE_DAYS);
        if (Duration.between(from, to).toDays() > maxDays) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST,
                    "报表区间不能超过 " + maxDays + " 天（" + bucketKey + " 粒度）");
        }
    }

    /**
     * 读取各档口的原始购买份数。
     *
     * @param from        区间起点
     * @param to          区间终点
     * @param windowIds   档口集合；null 表示全平台
     * @return 档口 ID 到份数的映射
     */
    private Map<Long, Long> loadQuantityByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        Map<Long, Long> quantities = new HashMap<>();
        List<WindowSalesAggregate> rows = reportMapper.selectSalesQuantityByWindow(from, to, windowIds);
        if (rows == null) {
            return quantities;
        }
        for (WindowSalesAggregate row : rows) {
            quantities.put(row.getWindowId(), row.getPaidQuantity() == null ? 0L : row.getPaidQuantity());
        }
        return quantities;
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
    private Map<Long, String> loadWindowNames(List<Long> windowIds) {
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
     * 金额零值，统一保留两位小数。
     *
     * @return 0.00
     */
    private static BigDecimal zeroAmount() {
        return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 一个区间的聚合结果；主报表与对比基期共用同一套结构。
     *
     * @param from               区间起点
     * @param to                 区间终点
     * @param orderCount         已支付订单数
     * @param grossAmount        应付金额合计
     * @param averageOrderAmount 客单价
     * @param paidQuantity       原始购买份数
     * @param windows            档口明细
     * @param trend              趋势点
     */
    private record Aggregate(LocalDateTime from, LocalDateTime to, long orderCount, BigDecimal grossAmount,
                             BigDecimal averageOrderAmount, long paidQuantity, List<AdminSalesWindowVO> windows,
                             List<SalesTrendPointVO> trend) {

        /**
         * 构造全零聚合结果，用于范围内没有数据的情况。
         *
         * @param from 区间起点
         * @param to   区间终点
         * @return 零值聚合
         */
        static Aggregate empty(LocalDateTime from, LocalDateTime to) {
            return new Aggregate(from, to, 0L, zeroAmount(), zeroAmount(), 0L, List.of(), List.of());
        }
    }

    /**
     * 一个对比基期的描述。
     *
     * @param label 对比口径标识
     * @param from  基期起点（含）
     * @param to    基期终点（不含）
     */
    private record ComparisonSpec(String label, LocalDateTime from, LocalDateTime to) {
    }
}
