package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.statistics.mapper.AdminSalesReportMapper;
import com.hbue.ordering.statistics.model.RefundSalesAggregate;
import com.hbue.ordering.statistics.model.SalesTrendPointDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;
import com.hbue.ordering.statistics.service.AdminSalesReportService;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import com.hbue.ordering.statistics.vo.AdminOverviewComparisonVO;
import com.hbue.ordering.statistics.vo.AdminOverviewVO;
import com.hbue.ordering.statistics.vo.AdminSalesComparisonVO;
import com.hbue.ordering.statistics.vo.AdminSalesReportVO;
import com.hbue.ordering.statistics.vo.AdminSalesRestaurantVO;
import com.hbue.ordering.statistics.vo.AdminSalesWindowVO;
import com.hbue.ordering.statistics.vo.SalesTrendPointVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理端经营报表业务实现。
 *
 * <p>数据范围、区间校验与名称补全统一由 {@link AdminReportSupport} 承担，本类只负责
 * 报表口径聚合：销售额来自 {@code statistics_sales_events.payable_amount}，份数来自
 * {@code statistics_sales_event_items.quantity}，两者都以首次支付时间归属区间，退款不冲减；
 * 退款金额来自 {@code statistics_refund_events.amount}，按退款完成时间落入区间，
 * 净额 = 区间销售额 − 区间退款金额（现金口径，不回溯调整原支付区间）。</p>
 *
 * <p>金额与份数分两条聚合查询执行，避免事件头与明细连接后金额被重复累计；档口明细、
 * 食堂汇总、趋势与对比基期都从同一批事实聚合，保证同一响应内各层级合计一致。</p>
 *
 * <p>除完整报表外，本类还输出轻量概览（只含标量、趋势、头部档口与环比标量）与 CSV 导出，
 * 三者复用同一套范围解析和聚合口径。</p>
 *
 * <p>P3 起增加两层治理能力：区间被预聚合物化覆盖时优先读取预聚合行，否则回退实时明细，
 * 两条路径口径完全一致；聚合结果按「数据范围指纹 + 区间 + 粒度 + 对比口径」写入短时缓存，
 * 支付/退款投影或预聚合任务完成后通过版本号失效。CSV 导出额外受频次限制并记录管理审计。</p>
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
     * 导出审计动作编码：经营报表导出。
     */
    static final String EXPORT_ACTION = "REPORT_EXPORT";

    /**
     * 导出审计目标类型：统计报表。
     */
    static final String EXPORT_TARGET_TYPE = "STATISTICS_REPORT";

    /**
     * 支持的对比口径。
     */
    private static final Set<String> COMPARE_LABELS = Set.of("PREVIOUS", "YEAR");

    /**
     * 概览返回的头部档口数默认值。
     */
    private static final int DEFAULT_TOP_LIMIT = 8;

    /**
     * 概览返回的头部档口数上限。
     */
    private static final int MAX_TOP_LIMIT = 20;

    /**
     * 报表聚合数据访问对象。
     */
    private final AdminSalesReportMapper reportMapper;

    /**
     * 管理端报表共享支撑组件。
     */
    private final AdminReportSupport support;

    /**
     * 预聚合物化覆盖判断与读取服务。
     */
    private final StatisticsPreAggregationService aggregation;

    /**
     * 管理端报表短时缓存。
     */
    private final AdminReportCacheService cache;

    /**
     * 导出频次限制器。
     */
    private final AdminReportExportGuard exportGuard;

    /**
     * 管理操作审计记录器，用于记录导出动作。
     */
    private final ManagementAuditLogger auditLogger;

    /**
     * 注入报表 Mapper、共享支撑组件、预聚合服务、缓存、导出限流与审计记录器。
     *
     * @param reportMapper 报表聚合数据访问对象
     * @param support      管理端报表共享支撑组件
     * @param aggregation  预聚合覆盖判断与读取服务
     * @param cache        管理端报表短时缓存
     * @param exportGuard  导出频次限制器
     * @param auditLogger  管理操作审计记录器
     */
    public AdminSalesReportServiceImpl(AdminSalesReportMapper reportMapper,
                                       AdminReportSupport support,
                                       StatisticsPreAggregationService aggregation,
                                       AdminReportCacheService cache,
                                       AdminReportExportGuard exportGuard,
                                       ManagementAuditLogger auditLogger) {
        this.reportMapper = reportMapper;
        this.support = support;
        this.aggregation = aggregation;
        this.cache = cache;
        this.exportGuard = exportGuard;
        this.auditLogger = auditLogger;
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
     * @return 汇总值、分档口明细、分食堂汇总、趋势点与对比基期
     */
    @Override
    public AdminSalesReportVO summarize(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                                       LocalDateTime from, LocalDateTime to) {
        String bucketKey = support.normalizeBucket(bucket);
        String pattern = support.trendPattern(bucketKey);
        support.requireValidRange(operatorId, bucketKey, from, to);
        List<ComparisonSpec> specs = comparisonSpecs(compare, from, to);

        // 范围解析在缓存之前完成：越权或无效请求不得命中缓存，也不把范围解析结果放进缓存。
        ResolvedScope scope = support.resolveScope(operatorId, windowId, restaurantId);
        StringBuilder compareKey = new StringBuilder();
        for (ComparisonSpec spec : specs) {
            if (compareKey.length() > 0) {
                compareKey.append(',');
            }
            compareKey.append(spec.label());
        }
        String cacheKey = cache.key("sales-report", AdminReportSupport.scopeFingerprint(scope),
                bucketKey, compareKey, from, to);
        AdminSalesReportVO cached = cache.get(cacheKey, AdminSalesReportVO.class);
        if (cached != null) {
            return cached;
        }

        Aggregate base = aggregate(scope.queryWindowIds(), scope.windowRestaurants(), from, to, pattern, bucketKey);

        // 对比基期与主报表同口径、同范围，只是换成平移后的区间。
        List<AdminSalesComparisonVO> comparisons = new ArrayList<>(specs.size());
        for (ComparisonSpec spec : specs) {
            support.requireValidRange(operatorId, bucketKey, spec.from(), spec.to());
            Aggregate part = aggregate(scope.queryWindowIds(), scope.windowRestaurants(),
                    spec.from(), spec.to(), pattern, bucketKey);
            comparisons.add(new AdminSalesComparisonVO(spec.label(), part.from(), part.to(), part.orderCount(),
                    part.grossAmount(), part.averageOrderAmount(), part.paidQuantity(),
                    part.windows(), part.restaurants(), part.trend(),
                    part.refundAmount(), part.refundOrderCount(), part.netAmount()));
        }

        AdminSalesReportVO result = new AdminSalesReportVO(base.from(), base.to(), scope.requestedWindowId(),
                base.orderCount(), base.grossAmount(), base.averageOrderAmount(), base.paidQuantity(),
                base.windows(), base.restaurants(), base.trend(), comparisons,
                base.refundAmount(), base.refundOrderCount(), base.netAmount());
        cache.put(cacheKey, result);
        return result;
    }

    /**
     * 输出运营工作台首页使用的轻量概览。
     *
     * <p>与完整报表共用同一套范围与聚合口径，但只返回标量、趋势、销售额最高的若干档口
     * 与环比标量：对比基期只执行标量聚合，不返回基期明细与趋势，减少首页请求的传输量。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID
     * @param restaurantId 可选食堂 ID
     * @param bucket       趋势粒度 HOUR/DAY/WEEK/MONTH/YEAR，默认 DAY
     * @param compare      仅支持 PREVIOUS；空或 NONE 表示不返回环比
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @param topLimit     返回销售额最高的档口数，默认 8，范围 1-20
     * @return 轻量概览
     */
    @Override
    public AdminOverviewVO overview(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                                    LocalDateTime from, LocalDateTime to, int topLimit) {
        String bucketKey = support.normalizeBucket(bucket);
        String pattern = support.trendPattern(bucketKey);
        support.requireValidRange(operatorId, bucketKey, from, to);
        boolean wantPrevious = parseOverviewCompare(compare);
        int limit = normalizeTopLimit(topLimit);

        ResolvedScope scope = support.resolveScope(operatorId, windowId, restaurantId);
        String cacheKey = cache.key("overview", AdminReportSupport.scopeFingerprint(scope),
                bucketKey, wantPrevious, limit, from, to);
        AdminOverviewVO cached = cache.get(cacheKey, AdminOverviewVO.class);
        if (cached != null) {
            return cached;
        }
        Aggregate base = aggregate(scope.queryWindowIds(), scope.windowRestaurants(), from, to, pattern, bucketKey);

        // 档口明细已按销售额降序返回，直接截取前 limit 条作为头部档口。
        List<AdminOverviewVO.TopWindow> topWindows = new ArrayList<>();
        for (AdminSalesWindowVO window : base.windows()) {
            if (topWindows.size() >= limit) {
                break;
            }
            topWindows.add(new AdminOverviewVO.TopWindow(window.windowId(), window.windowName(), window.grossAmount()));
        }

        AdminOverviewComparisonVO comparison = null;
        if (wantPrevious) {
            Duration span = Duration.between(from, to);
            LocalDateTime previousFrom = from.minus(span);
            support.requireValidRange(operatorId, bucketKey, previousFrom, from);
            Scalar previous = aggregateScalars(scope.queryWindowIds(), previousFrom, from);
            comparison = new AdminOverviewComparisonVO("PREVIOUS", previousFrom, from, previous.orderCount(),
                    previous.grossAmount(), previous.averageOrderAmount(), previous.paidQuantity());
        }

        AdminOverviewVO result = new AdminOverviewVO(base.from(), base.to(), scope.requestedWindowId(),
                base.orderCount(), base.grossAmount(), base.averageOrderAmount(), base.paidQuantity(),
                base.trend(), topWindows, comparison);
        cache.put(cacheKey, result);
        return result;
    }

    /**
     * 生成经营报表 CSV。
     *
     * <p>导出内容与页面报表使用同一份聚合结果，避免页面与导出各算一套；CSV 由
     * {@link AdminReportCsvWriter} 生成，含 UTF-8 BOM、字段转义与公式注入防护。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID
     * @param restaurantId 可选食堂 ID
     * @param bucket       趋势粒度
     * @param compare      对比口径
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 带 BOM 的 CSV 字节
     */
    @Override
    public byte[] exportCsv(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                            LocalDateTime from, LocalDateTime to) {
        // 导出属于读取动作，不走 @Audited 的写操作切面，按审计组件约定手工记录「谁在什么范围导出什么区间」。
        Map<String, Object> auditSnapshot = new LinkedHashMap<>();
        auditSnapshot.put("from", from);
        auditSnapshot.put("to", to);
        auditSnapshot.put("bucket", bucket);
        auditSnapshot.put("compare", compare);
        auditSnapshot.put("windowId", windowId);
        auditSnapshot.put("restaurantId", restaurantId);
        String targetId = from + "~" + to;
        try {
            // 先限流再聚合：超过频次上限直接拒绝，不触发表格聚合与 CSV 生成。
            exportGuard.check(operatorId);
            byte[] csv = AdminReportCsvWriter.write(
                    summarize(operatorId, windowId, restaurantId, bucket, compare, from, to));
            auditSnapshot.put("bytes", csv.length);
            auditLogger.record(operatorId, EXPORT_ACTION, EXPORT_TARGET_TYPE, targetId, null, auditSnapshot, true);
            return csv;
        } catch (BusinessException exception) {
            // 参数校验失败、范围越权、频次超限等业务失败也留痕，便于排查异常导出尝试。
            auditLogger.record(operatorId, EXPORT_ACTION, EXPORT_TARGET_TYPE, targetId, null, auditSnapshot,
                    false, exception.getErrorCode().code());
            throw exception;
        } catch (RuntimeException exception) {
            auditLogger.record(operatorId, EXPORT_ACTION, EXPORT_TARGET_TYPE, targetId, null, auditSnapshot,
                    false, CommonErrorCode.INTERNAL_ERROR.code());
            throw exception;
        }
    }

    /**
     * 聚合一个区间：档口明细、食堂汇总、汇总值与趋势。
     *
     * <p>区间被预聚合物化覆盖时读取预聚合行，否则回退实时明细聚合；两条路径返回结构一致。
     * 预聚合路径下，档口级退款金额取预聚合行，但区间退款订单数回到退款事实表重新按订单去重，
     * 避免同一订单跨周期多笔退款在按周期汇总时被重复计数。</p>
     *
     * @param queryWindowIds    参与聚合的档口；null 表示全平台
     * @param windowRestaurants 档口到食堂的映射，用于食堂归组与响应归组
     * @param from              区间起点（含）
     * @param to                区间终点（不含）
     * @param pattern           趋势日期格式白名单
     * @param bucketKey         已归一化的趋势粒度
     * @return 该区间的聚合结果；无数据时返回零值
     */
    private Aggregate aggregate(List<Long> queryWindowIds, Map<Long, Long> windowRestaurants,
                                LocalDateTime from, LocalDateTime to, String pattern, String bucketKey) {
        if (queryWindowIds != null && queryWindowIds.isEmpty()) {
            return Aggregate.empty(from, to);
        }
        boolean covered = covered(from, to);
        List<WindowSalesAggregate> moneyRows = covered
                ? aggregation.salesByWindow(from, to, queryWindowIds)
                : reportMapper.selectSalesByWindow(from, to, queryWindowIds);
        // 退款按退款完成时间独立聚合：即使区间内没有支付流水，只要发生跨期退款也要如实返回负净额。
        List<RefundSalesAggregate> refundRows = covered
                ? aggregation.refundByWindow(from, to, queryWindowIds)
                : reportMapper.selectRefundByWindow(from, to, queryWindowIds);
        boolean noMoney = moneyRows == null || moneyRows.isEmpty();
        boolean noRefund = refundRows == null || refundRows.isEmpty();
        if (noMoney && noRefund) {
            return Aggregate.empty(from, to);
        }

        Map<Long, Long> quantityByWindow = noMoney ? Map.of()
                : (covered
                ? loadPreAggQuantityByWindow(from, to, queryWindowIds)
                : loadQuantityByWindow(from, to, queryWindowIds));
        Map<Long, WindowSalesAggregate> moneyByWindow = new HashMap<>();
        Map<Long, RefundSalesAggregate> refundByWindow = new HashMap<>();
        // 档口集合取支付与退款的并集：只有退款没有支付流水的档口也要出现在明细中，否则汇总与明细对不上。
        Set<Long> windowIds = new LinkedHashSet<>();
        if (moneyRows != null) {
            for (WindowSalesAggregate row : moneyRows) {
                moneyByWindow.put(row.getWindowId(), row);
                windowIds.add(row.getWindowId());
            }
        }
        if (refundRows != null) {
            for (RefundSalesAggregate row : refundRows) {
                refundByWindow.put(row.getWindowId(), row);
                windowIds.add(row.getWindowId());
            }
        }
        // 名称失败不影响金额与份数，前端按编号兜底展示。
        Map<Long, String> names = support.loadWindowNames(new ArrayList<>(windowIds));

        // 预聚合路径的区间退款订单数必须按整个区间重新去重，不能直接累加各周期去重值。
        Long preAggRefundOrderCount = covered
                ? reportMapper.selectRefundOrderCount(from, to, queryWindowIds)
                : null;

        List<AdminSalesWindowVO> windowRows = new ArrayList<>(windowIds.size());
        long totalOrders = 0L;
        long totalQuantity = 0L;
        BigDecimal totalAmount = BigDecimal.ZERO;
        BigDecimal totalRefund = BigDecimal.ZERO;
        long totalRefundOrders = 0L;
        for (Long windowId : windowIds) {
            WindowSalesAggregate money = moneyByWindow.get(windowId);
            long orders = money == null || money.getOrderCount() == null ? 0L : money.getOrderCount();
            BigDecimal amount = money == null || money.getGrossAmount() == null ? BigDecimal.ZERO : money.getGrossAmount();
            long quantity = quantityByWindow.getOrDefault(windowId, 0L);
            RefundSalesAggregate refund = refundByWindow.get(windowId);
            BigDecimal refundAmount = refund == null || refund.getRefundAmount() == null
                    ? BigDecimal.ZERO : refund.getRefundAmount();
            long refundOrders = refund == null || refund.getRefundOrderCount() == null
                    ? 0L : refund.getRefundOrderCount();
            totalOrders += orders;
            totalAmount = totalAmount.add(amount);
            totalQuantity += quantity;
            totalRefund = totalRefund.add(refundAmount);
            totalRefundOrders += refundOrders;
            windowRows.add(new AdminSalesWindowVO(windowId, windowRestaurants.get(windowId),
                    names.get(windowId), orders, amount, quantity, refundAmount, net(amount, refundAmount)));
        }
        if (preAggRefundOrderCount != null) {
            totalRefundOrders = preAggRefundOrderCount;
        }
        // 金额降序、同额按档口主键升序；只有退款的档口金额为 0 自然排在后部，顺序与原有 SQL 排序一致。
        windowRows.sort(Comparator.comparing(AdminSalesWindowVO::grossAmount,
                        Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
                .thenComparing(AdminSalesWindowVO::windowId, Comparator.nullsLast(Comparator.<Long>naturalOrder())));

        BigDecimal average = AdminReportSupport.averageOrderAmount(totalAmount, totalOrders);
        return new Aggregate(from, to, totalOrders, totalAmount, average, totalQuantity,
                totalRefund, totalRefundOrders, net(totalAmount, totalRefund),
                windowRows, buildRestaurantRows(windowRows, windowRestaurants),
                loadTrend(from, to, queryWindowIds, pattern, bucketKey, covered));
    }

    /**
     * 只聚合标量指标（订单数、销售额、客单价、份数），用于概览的环比基期。
     *
     * <p>不查询趋势、档口名称与食堂名称，也不返回任何明细，减少一次对比请求的开销。</p>
     *
     * @param queryWindowIds 参与聚合的档口；null 表示全平台
     * @param from           区间起点（含）
     * @param to             区间终点（不含）
     * @return 标量聚合；无数据时返回零值
     */
    private Scalar aggregateScalars(List<Long> queryWindowIds, LocalDateTime from, LocalDateTime to) {
        if (queryWindowIds != null && queryWindowIds.isEmpty()) {
            return Scalar.empty();
        }
        boolean covered = covered(from, to);
        List<WindowSalesAggregate> moneyRows = covered
                ? aggregation.salesByWindow(from, to, queryWindowIds)
                : reportMapper.selectSalesByWindow(from, to, queryWindowIds);
        if (moneyRows == null || moneyRows.isEmpty()) {
            return Scalar.empty();
        }
        long totalOrders = 0L;
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (WindowSalesAggregate row : moneyRows) {
            totalOrders += row.getOrderCount() == null ? 0L : row.getOrderCount();
            totalAmount = totalAmount.add(row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount());
        }
        long totalQuantity = 0L;
        List<WindowSalesAggregate> quantityRows = covered
                ? aggregation.quantityByWindow(from, to, queryWindowIds)
                : reportMapper.selectSalesQuantityByWindow(from, to, queryWindowIds);
        if (quantityRows != null) {
            for (WindowSalesAggregate row : quantityRows) {
                totalQuantity += row.getPaidQuantity() == null ? 0L : row.getPaidQuantity();
            }
        }
        return new Scalar(totalOrders, totalAmount, AdminReportSupport.averageOrderAmount(totalAmount, totalOrders),
                totalQuantity);
    }

    /**
     * 把档口明细按食堂归组为服务端食堂汇总。
     *
     * <p>没有食堂归属的档口（{@code restaurantId == null}）归入同一组并以 null 标识，
     * 前端按「未归属食堂」展示；食堂名称补全失败只影响展示文案，不影响金额与订单数。</p>
     *
     * @param windowRows        档口明细
     * @param windowRestaurants 档口到食堂的映射
     * @return 按销售额降序排列的食堂汇总；无档口时返回空列表
     */
    private List<AdminSalesRestaurantVO> buildRestaurantRows(List<AdminSalesWindowVO> windowRows,
                                                             Map<Long, Long> windowRestaurants) {
        if (windowRows == null || windowRows.isEmpty()) {
            return List.of();
        }
        Map<Long, RestaurantAccumulator> grouped = new LinkedHashMap<>();
        for (AdminSalesWindowVO window : windowRows) {
            Long restaurantId = window.restaurantId();
            if (restaurantId == null) {
                restaurantId = windowRestaurants.get(window.windowId());
            }
            RestaurantAccumulator accumulator = grouped.computeIfAbsent(restaurantId, key -> new RestaurantAccumulator());
            accumulator.orders += window.orderCount();
            accumulator.amount = accumulator.amount.add(
                    window.grossAmount() == null ? BigDecimal.ZERO : window.grossAmount());
            accumulator.quantity += window.paidQuantity();
            accumulator.refund = accumulator.refund.add(
                    window.refundAmount() == null ? BigDecimal.ZERO : window.refundAmount());
        }
        Map<Long, String> names = support.loadRestaurantNames(new ArrayList<>(grouped.keySet()));
        List<AdminSalesRestaurantVO> rows = new ArrayList<>(grouped.size());
        for (Map.Entry<Long, RestaurantAccumulator> entry : grouped.entrySet()) {
            Long restaurantId = entry.getKey();
            RestaurantAccumulator accumulator = entry.getValue();
            rows.add(new AdminSalesRestaurantVO(restaurantId,
                    restaurantId == null ? null : names.get(restaurantId),
                    accumulator.orders, accumulator.amount,
                    AdminReportSupport.averageOrderAmount(accumulator.amount, accumulator.orders),
                    accumulator.quantity, accumulator.refund, net(accumulator.amount, accumulator.refund)));
        }
        // 金额降序；同额按食堂主键升序，未归属食堂（null）排在最后，保证导出与展示顺序稳定。
        Comparator<AdminSalesRestaurantVO> byAmount = Comparator.comparing(
                AdminSalesRestaurantVO::grossAmount,
                Comparator.nullsFirst(Comparator.<BigDecimal>naturalOrder()));
        rows.sort(byAmount.reversed()
                .thenComparing(AdminSalesRestaurantVO::restaurantId,
                        Comparator.nullsLast(Comparator.<Long>naturalOrder())));
        return rows;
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
     * 解析概览的对比口径：只接受 PREVIOUS。
     *
     * <p>首页指标卡只需要环比，不支持同比与 BOTH，避免前端误以为会拿到完整对比基期。</p>
     *
     * @param compare 对比口径原文
     * @return true 表示需要返回环比标量
     */
    private boolean parseOverviewCompare(String compare) {
        if (compare == null || compare.isBlank()) {
            return false;
        }
        String key = compare.trim().toUpperCase();
        if (key.isEmpty() || "NONE".equals(key)) {
            return false;
        }
        if (!"PREVIOUS".equals(key)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "概览对比只支持 PREVIOUS");
        }
        return true;
    }

    /**
     * 校验并归一化概览头部档口条数。
     *
     * @param topLimit 客户端传入条数；0 按默认值处理
     * @return 1 到 20 之间的条数
     */
    private int normalizeTopLimit(int topLimit) {
        if (topLimit == 0) {
            return DEFAULT_TOP_LIMIT;
        }
        if (topLimit < 1 || topLimit > MAX_TOP_LIMIT) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "概览档口条数只支持 1-20");
        }
        return topLimit;
    }

    /**
     * 读取按时间粒度拆分的流水趋势与份数。
     *
     * <p>金额与份数分别查询后按时间标签合并：直接连接明细会让金额与订单数按明细行翻倍。
     * 某时间点只有金额没有份数时补 0，保证每个点结构完整。区间被预聚合覆盖时读取预聚合趋势，
     * 否则读取事实表明细趋势，二者时间标签格式一致。</p>
     *
     * @param from      区间起点
     * @param to        区间终点
     * @param windowIds 档口集合；null 表示全平台
     * @param pattern   日期格式白名单
     * @param bucketKey 已归一化的趋势粒度
     * @param covered   是否走预聚合
     * @return 按时间升序的趋势点
     */
    private List<SalesTrendPointVO> loadTrend(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                              String pattern, String bucketKey, boolean covered) {
        List<SalesTrendPointDO> rows = covered
                ? aggregation.salesTrend(from, to, windowIds, bucketKey, pattern)
                : reportMapper.selectSalesTrend(from, to, windowIds, pattern);
        if (rows == null || rows.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, Long> quantityByPeriod = new HashMap<>();
        List<SalesTrendPointDO> quantityRows = covered
                ? aggregation.quantityTrend(from, to, windowIds, bucketKey, pattern)
                : reportMapper.selectQuantityTrend(from, to, windowIds, pattern);
        if (quantityRows != null) {
            for (SalesTrendPointDO row : quantityRows) {
                if (row.getPeriod() != null) {
                    quantityByPeriod.put(row.getPeriod(),
                            row.getPaidQuantity() == null ? 0L : row.getPaidQuantity());
                }
            }
        }
        List<SalesTrendPointVO> trend = new ArrayList<>(rows.size());
        for (SalesTrendPointDO row : rows) {
            trend.add(new SalesTrendPointVO(row.getPeriod(),
                    row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount(),
                    row.getOrderCount() == null ? 0L : row.getOrderCount(),
                    quantityByPeriod.getOrDefault(row.getPeriod(), 0L)));
        }
        return trend;
    }

    /**
     * 判断区间能否走预聚合；覆盖判断异常时按未覆盖回退实时明细。
     *
     * @param from 区间起点
     * @param to   区间终点
     * @return true 表示可走预聚合
     */
    private boolean covered(LocalDateTime from, LocalDateTime to) {
        try {
            return aggregation.isCovered(from, to);
        } catch (RuntimeException exception) {
            log.warn("预聚合覆盖判断失败，回退实时明细聚合", exception);
            return false;
        }
    }

    /**
     * 读取预聚合的各档口原始购买份数。
     *
     * @param from      区间起点
     * @param to        区间终点
     * @param windowIds 档口集合；null 表示全平台
     * @return 档口 ID 到份数的映射
     */
    private Map<Long, Long> loadPreAggQuantityByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        Map<Long, Long> quantities = new HashMap<>();
        List<WindowSalesAggregate> rows = aggregation.quantityByWindow(from, to, windowIds);
        if (rows == null) {
            return quantities;
        }
        for (WindowSalesAggregate row : rows) {
            quantities.put(row.getWindowId(), row.getPaidQuantity() == null ? 0L : row.getPaidQuantity());
        }
        return quantities;
    }

    /**
     * 读取各档口的原始购买份数。
     *
     * @param from      区间起点
     * @param to        区间终点
     * @param windowIds 档口集合；null 表示全平台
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
     * 一个区间的聚合结果；主报表与对比基期共用同一套结构。
     *
     * @param from               区间起点
     * @param to                 区间终点
     * @param orderCount         已支付订单数
     * @param grossAmount        应付金额合计
     * @param averageOrderAmount 客单价
     * @param paidQuantity       原始购买份数
     * @param refundAmount       区间内完成退款的金额合计
     * @param refundOrderCount   区间内发生退款的订单数（按订单去重）
     * @param netAmount          区间内净额 = grossAmount − refundAmount
     * @param windows            档口明细
     * @param restaurants        食堂汇总
     * @param trend              趋势点
     */
    private record Aggregate(LocalDateTime from, LocalDateTime to, long orderCount, BigDecimal grossAmount,
                             BigDecimal averageOrderAmount, long paidQuantity,
                             BigDecimal refundAmount, long refundOrderCount, BigDecimal netAmount,
                             List<AdminSalesWindowVO> windows,
                             List<AdminSalesRestaurantVO> restaurants, List<SalesTrendPointVO> trend) {

        /**
         * 构造全零聚合结果，用于范围内没有数据的情况。
         *
         * @param from 区间起点
         * @param to   区间终点
         * @return 零值聚合
         */
        static Aggregate empty(LocalDateTime from, LocalDateTime to) {
            return new Aggregate(from, to, 0L, AdminReportSupport.zeroAmount(), AdminReportSupport.zeroAmount(),
                    0L, AdminReportSupport.zeroAmount(), 0L, AdminReportSupport.zeroAmount(),
                    List.of(), List.of(), List.of());
        }
    }

    /**
     * 计算净额 = 销售额 − 退款金额，统一保留两位小数；跨期退款导致结果为负时原样返回。
     *
     * @param grossAmount  区间销售额（应付金额合计）
     * @param refundAmount 区间退款金额合计
     * @return 两位小数的净额
     */
    private static BigDecimal net(BigDecimal grossAmount, BigDecimal refundAmount) {
        BigDecimal gross = grossAmount == null ? BigDecimal.ZERO : grossAmount;
        BigDecimal refund = refundAmount == null ? BigDecimal.ZERO : refundAmount;
        return gross.subtract(refund).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 只含标量的区间聚合结果，用于概览的环比基期。
     *
     * @param orderCount         已支付订单数
     * @param grossAmount        应付金额合计
     * @param averageOrderAmount 客单价
     * @param paidQuantity       原始购买份数
     */
    private record Scalar(long orderCount, BigDecimal grossAmount, BigDecimal averageOrderAmount,
                          long paidQuantity) {

        /**
         * 构造零值标量聚合。
         *
         * @return 零值标量
         */
        static Scalar empty() {
            return new Scalar(0L, AdminReportSupport.zeroAmount(), AdminReportSupport.zeroAmount(), 0L);
        }
    }

    /**
     * 食堂归组时的可变累加器，只在单次请求内使用。
     */
    private static final class RestaurantAccumulator {

        /**
         * 累计订单数。
         */
        private long orders;

        /**
         * 累计金额。
         */
        private BigDecimal amount = BigDecimal.ZERO;

        /**
         * 累计份数。
         */
        private long quantity;

        /**
         * 累计退款金额。
         */
        private BigDecimal refund = BigDecimal.ZERO;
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
