package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.StatisticsPreAggregationMapper;
import com.hbue.ordering.statistics.model.ChannelSalesAggregate;
import com.hbue.ordering.statistics.model.HourlySalesAggregate;
import com.hbue.ordering.statistics.model.PreAggMetaDO;
import com.hbue.ordering.statistics.model.ProductSalesAggregate;
import com.hbue.ordering.statistics.model.ProductWindowKey;
import com.hbue.ordering.statistics.model.RefundSalesAggregate;
import com.hbue.ordering.statistics.model.SalesTrendPointDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

/**
 * 管理端报表预聚合查询实现。
 *
 * <p>覆盖判断完全以 {@code statistics_preagg_meta} 为准：只有请求区间两端都是自然日零点，
 * 且完全落在已完整物化的自然日闭区间内，才允许读取预聚合；否则调用方必须回退实时明细。
 * 该规则保证「预聚合已覆盖」与「预聚合内容完整」等价，避免把尚未物化的日期当成零数据返回。</p>
 *
 * <p>周期选择规则：区间起止都是某月 1 日零点时读取 MONTH 行（按自然月整月聚合），
 * 其余已覆盖区间读取 DAY 行；趋势固定读取 DAY 行（HOUR 粒度读取日时段表），
 * 保证跨月长区间的日/周/月/年趋势点仍然精确到天。</p>
 *
 * <p>所有读取方法在未覆盖时抛出 {@link IllegalStateException} 而不是返回空列表：
 * 空列表会被上层解释为「区间内没有成交」，把调用错误伪装成业务零值比直接失败更危险。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Service
public class StatisticsPreAggregationServiceImpl implements StatisticsPreAggregationService {

    /**
     * HOUR 趋势粒度标识，与 {@code AdminReportSupport} 的粒度白名单一致。
     */
    private static final String BUCKET_HOUR = "HOUR";

    /**
     * 预聚合数据访问对象。
     */
    private final StatisticsPreAggregationMapper mapper;

    /**
     * 注入预聚合 Mapper。
     *
     * @param mapper 预聚合数据访问对象
     */
    public StatisticsPreAggregationServiceImpl(StatisticsPreAggregationMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 判断请求区间能否走预聚合。
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return true 表示可走预聚合
     */
    @Override
    public boolean isCovered(LocalDateTime from, LocalDateTime to) {
        return granularity(from, to) != Granularity.NONE;
    }

    /**
     * 计算请求区间可用的预聚合粒度。
     *
     * <p>先校验区间端点与元数据范围，再判断是否按自然月对齐。元数据查询失败或缺失
     * 一律按未覆盖处理，让上层回退实时明细，而不是假定已物化。</p>
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 预聚合粒度
     */
    @Override
    public Granularity granularity(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null || !to.isAfter(from)) {
            return Granularity.NONE;
        }
        if (!isMidnight(from) || !isMidnight(to)) {
            return Granularity.NONE;
        }
        PreAggMetaDO meta = mapper.selectMeta();
        if (meta == null || meta.getFirstMaterializedDate() == null || meta.getLastMaterializedDate() == null) {
            return Granularity.NONE;
        }
        LocalDate fromDate = from.toLocalDate();
        LocalDate toDateExclusive = to.toLocalDate();
        // 区间必须完全落在已物化的闭区间内：起点不早于最早物化日，终点不晚于最晚物化日的次日零点。
        if (fromDate.isBefore(meta.getFirstMaterializedDate())
                || toDateExclusive.isAfter(meta.getLastMaterializedDate().plusDays(1))) {
            return Granularity.NONE;
        }
        boolean monthAligned = fromDate.getDayOfMonth() == 1 && toDateExclusive.getDayOfMonth() == 1;
        return monthAligned ? Granularity.MONTH : Granularity.DAY;
    }

    /**
     * 按档口读取预聚合的订单数与应付金额。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个档口的订单数与金额
     */
    @Override
    public List<WindowSalesAggregate> salesByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectSalesByWindow(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 按档口读取预聚合的原始购买份数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个档口的份数
     */
    @Override
    public List<WindowSalesAggregate> quantityByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectQuantityByWindow(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 按档口读取预聚合的退款金额与退款订单数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个档口的退款金额与退款订单数
     */
    @Override
    public List<RefundSalesAggregate> refundByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectRefundByWindow(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 读取预聚合的流水趋势。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @param bucketKey 已归一化的趋势粒度
     * @param pattern   MySQL DATE_FORMAT 白名单格式
     * @return 流水趋势点
     */
    @Override
    public List<SalesTrendPointDO> salesTrend(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                              String bucketKey, String pattern) {
        requireKeys(from, to);
        DayKeys keys = dayKeys(from, to);
        if (BUCKET_HOUR.equals(bucketKey)) {
            return mapper.selectHourlySalesTrend(keys.fromKey(), keys.toKey(), windowIds);
        }
        return mapper.selectDailySalesTrend(keys.fromKey(), keys.toKey(), windowIds, pattern);
    }

    /**
     * 读取预聚合的份数趋势。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @param bucketKey 已归一化的趋势粒度
     * @param pattern   MySQL DATE_FORMAT 白名单格式
     * @return 份数趋势点
     */
    @Override
    public List<SalesTrendPointDO> quantityTrend(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                                 String bucketKey, String pattern) {
        requireKeys(from, to);
        DayKeys keys = dayKeys(from, to);
        if (BUCKET_HOUR.equals(bucketKey)) {
            return mapper.selectHourlyQuantityTrend(keys.fromKey(), keys.toKey(), windowIds);
        }
        return mapper.selectDailyQuantityTrend(keys.fromKey(), keys.toKey(), windowIds, pattern);
    }

    /**
     * 按小时读取预聚合的订单数与应付金额。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每小时订单数与金额
     */
    @Override
    public List<HourlySalesAggregate> salesByHour(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectSalesByHour(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 按小时读取预聚合的原始购买份数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每小时份数
     */
    @Override
    public List<HourlySalesAggregate> quantityByHour(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectQuantityByHour(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 按支付渠道读取预聚合的订单数与应付金额。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个渠道的订单数与金额
     */
    @Override
    public List<ChannelSalesAggregate> channelSales(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectChannelSales(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 按支付渠道读取预聚合的原始购买份数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个渠道的份数
     */
    @Override
    public List<ChannelSalesAggregate> channelQuantity(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectChannelQuantity(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 读取预聚合的菜品排行。
     *
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @param windowIds    档口集合；null 表示全平台
     * @param limit        返回条数上限
     * @param sortByAmount 是否按行金额合计排序
     * @return 按请求口径排序的菜品聚合
     */
    @Override
    public List<ProductSalesAggregate> productRanking(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                                      int limit, boolean sortByAmount) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectProductRanking(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds,
                limit, sortByAmount);
    }

    /**
     * 读取预聚合区间内缺少行金额的明细条数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 缺失条数
     */
    @Override
    public Long missingLineAmount(LocalDateTime from, LocalDateTime to, List<Long> windowIds) {
        PeriodKeys keys = requireKeys(from, to);
        return mapper.selectMissingLineAmount(keys.periodType(), keys.fromKey(), keys.toKey(), windowIds);
    }

    /**
     * 读取预聚合区间内指定组合的最新菜名快照。
     *
     * <p>固定读取 DAY 行按最近支付时间与明细主键倒序取第一条；组合为空时直接返回空列表，
     * 避免生成非法的空 IN 条件。</p>
     *
     * @param from  区间起点（含）
     * @param to    区间终点（不含）
     * @param pairs 档口与菜品组合，非空
     * @return 每个组合的最新菜名
     */
    @Override
    public List<ProductSalesAggregate> latestProductNames(LocalDateTime from, LocalDateTime to,
                                                          List<ProductWindowKey> pairs) {
        requireKeys(from, to);
        if (pairs == null || pairs.isEmpty()) {
            return List.of();
        }
        DayKeys keys = dayKeys(from, to);
        return mapper.selectLatestProductNames(keys.fromKey(), keys.toKey(), pairs);
    }

    /**
     * 校验区间已覆盖并返回查询用的周期键。
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 周期类型与起止键
     * @throws IllegalStateException 区间未被预聚合覆盖时抛出
     */
    private PeriodKeys requireKeys(LocalDateTime from, LocalDateTime to) {
        Granularity granularity = granularity(from, to);
        if (granularity == Granularity.NONE) {
            throw new IllegalStateException("请求区间未被预聚合覆盖，不能走预聚合查询");
        }
        if (granularity == Granularity.MONTH) {
            // 按自然月对齐时 to 必为某月 1 日零点，其年月就是开区间上界，可直接做字典序 < 比较。
            return new PeriodKeys(StatisticsPreAggregationWriter.PERIOD_MONTH,
                    YearMonth.from(from).toString(), YearMonth.from(to).toString());
        }
        return new PeriodKeys(StatisticsPreAggregationWriter.PERIOD_DAY,
                from.toLocalDate().toString(), to.toLocalDate().toString());
    }

    /**
     * 构造固定读取 DAY 行时的自然日键范围。
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 自然日键起止
     */
    private DayKeys dayKeys(LocalDateTime from, LocalDateTime to) {
        return new DayKeys(from.toLocalDate().toString(), to.toLocalDate().toString());
    }

    /**
     * 判断时间是否恰为自然日零点。
     *
     * @param time 待判断时间
     * @return true 表示零点整
     */
    private static boolean isMidnight(LocalDateTime time) {
        return time.getHour() == 0 && time.getMinute() == 0 && time.getSecond() == 0 && time.getNano() == 0;
    }

    /**
     * 预聚合查询的周期参数。
     *
     * @param periodType 周期类型 DAY / MONTH
     * @param fromKey    起始周期键（含）
     * @param toKey      结束周期键（不含）
     */
    private record PeriodKeys(String periodType, String fromKey, String toKey) {
    }

    /**
     * 固定读取 DAY 行时的自然日键范围。
     *
     * @param fromKey 起始自然日键（含）
     * @param toKey   结束自然日键（不含）
     */
    private record DayKeys(String fromKey, String toKey) {
    }
}
