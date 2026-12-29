package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.AdminSalesReportMapper;
import com.hbue.ordering.statistics.model.HourlySalesAggregate;
import com.hbue.ordering.statistics.service.AdminHourlyDistributionService;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import com.hbue.ordering.statistics.vo.AdminHourlyDistributionVO;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 管理端时段分布业务实现。
 *
 * <p>金额与份数分两条查询执行后按小时合并，避免事件头与明细连接导致金额和订单数翻倍；
 * 固定输出 0-23 共 24 项，无成交小时补零。餐次汇总由同一份小时结果在内存累加得到，
 * 不再执行额外 SQL，保证「小时合计 = 餐次合计 = 报表汇总」。</p>
 *
 * <p>餐次划分：早餐 [05:00, 10:00)、午餐 [10:00, 14:00)、晚餐 [16:00, 21:00)、
 * 其余时段归入其他时段；该划分集中在本类常量中，口径调整只需改一处。</p>
 *
 * <p>P3 起区间被预聚合物化覆盖时读取预聚合时段行（实时聚合上限 366 天，覆盖时放宽至 1096 天），
 * 否则回退实时明细；结果按范围指纹与请求参数写入短时缓存。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Service
public class AdminHourlyDistributionServiceImpl implements AdminHourlyDistributionService {

    /**
     * 小时数量：0-23。
     */
    private static final int HOURS_PER_DAY = 24;

    /**
     * 早餐编码。
     */
    static final String BREAKFAST = "BREAKFAST";

    /**
     * 午餐编码。
     */
    static final String LUNCH = "LUNCH";

    /**
     * 晚餐编码。
     */
    static final String DINNER = "DINNER";

    /**
     * 其他时段编码。
     */
    static final String OTHER = "OTHER";

    /**
     * 餐次编码与中文名的固定顺序。
     */
    private static final String[][] MEAL_PERIODS = {
            {BREAKFAST, "早餐"},
            {LUNCH, "午餐"},
            {DINNER, "晚餐"},
            {OTHER, "其他时段"}
    };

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
     * 注入报表 Mapper、共享支撑组件、预聚合服务与报表缓存。
     *
     * @param reportMapper 报表聚合数据访问对象
     * @param support      管理端报表共享支撑组件
     * @param aggregation  预聚合覆盖判断与读取服务
     * @param cache        管理端报表短时缓存
     */
    public AdminHourlyDistributionServiceImpl(AdminSalesReportMapper reportMapper,
                                              AdminReportSupport support,
                                              StatisticsPreAggregationService aggregation,
                                              AdminReportCacheService cache) {
        this.reportMapper = reportMapper;
        this.support = support;
        this.aggregation = aggregation;
        this.cache = cache;
    }

    /**
     * 查询区间内的时段分布。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；必须落在操作者范围内
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 24 小时与餐次分布
     */
    @Override
    public AdminHourlyDistributionVO distribution(Long operatorId, Long windowId, Long restaurantId,
                                                   LocalDateTime from, LocalDateTime to) {
        support.requireFixedRange(operatorId, from, to, AdminReportSupport.MAX_FIXED_RANGE_DAYS);
        ResolvedScope scope = support.resolveScope(operatorId, windowId, restaurantId);
        String cacheKey = cache.key("hourly-distribution", AdminReportSupport.scopeFingerprint(scope), from, to);
        AdminHourlyDistributionVO cached = cache.get(cacheKey, AdminHourlyDistributionVO.class);
        if (cached != null) {
            return cached;
        }
        AdminHourlyDistributionVO result = compute(scope, from, to);
        cache.put(cacheKey, result);
        return result;
    }

    /**
     * 计算时段与餐次分布；区间被预聚合覆盖时读取预聚合行，否则回退实时明细聚合。
     *
     * @param scope 已解析的数据范围
     * @param from  区间起点（含）
     * @param to    区间终点（不含）
     * @return 24 小时与餐次分布
     */
    private AdminHourlyDistributionVO compute(ResolvedScope scope, LocalDateTime from, LocalDateTime to) {
        long[] orders = new long[HOURS_PER_DAY];
        long[] quantities = new long[HOURS_PER_DAY];
        BigDecimal[] amounts = new BigDecimal[HOURS_PER_DAY];
        for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
            amounts[hour] = BigDecimal.ZERO;
        }

        List<Long> queryWindowIds = scope.queryWindowIds();
        boolean emptyScope = queryWindowIds != null && queryWindowIds.isEmpty();
        if (!emptyScope) {
            boolean covered = covered(from, to);
            List<HourlySalesAggregate> moneyRows = covered
                    ? aggregation.salesByHour(from, to, queryWindowIds)
                    : reportMapper.selectSalesByHour(from, to, queryWindowIds);
            if (moneyRows != null) {
                for (HourlySalesAggregate row : moneyRows) {
                    if (row.getHour() == null || row.getHour() < 0 || row.getHour() >= HOURS_PER_DAY) {
                        continue;
                    }
                    int hour = row.getHour();
                    orders[hour] += row.getOrderCount() == null ? 0L : row.getOrderCount();
                    amounts[hour] = amounts[hour].add(
                            row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount());
                }
            }
            List<HourlySalesAggregate> quantityRows = covered
                    ? aggregation.quantityByHour(from, to, queryWindowIds)
                    : reportMapper.selectQuantityByHour(from, to, queryWindowIds);
            if (quantityRows != null) {
                for (HourlySalesAggregate row : quantityRows) {
                    if (row.getHour() == null || row.getHour() < 0 || row.getHour() >= HOURS_PER_DAY) {
                        continue;
                    }
                    quantities[row.getHour()] += row.getPaidQuantity() == null ? 0L : row.getPaidQuantity();
                }
            }
        }

        // 餐次累加器按固定顺序初始化，保证无数据时也返回四个完整餐次。
        long[] mealOrders = new long[MEAL_PERIODS.length];
        long[] mealQuantities = new long[MEAL_PERIODS.length];
        BigDecimal[] mealAmounts = new BigDecimal[MEAL_PERIODS.length];
        for (int index = 0; index < MEAL_PERIODS.length; index++) {
            mealAmounts[index] = BigDecimal.ZERO;
        }

        List<AdminHourlyDistributionVO.HourRow> hours = new ArrayList<>(HOURS_PER_DAY);
        for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
            hours.add(new AdminHourlyDistributionVO.HourRow(hour, orders[hour], amounts[hour], quantities[hour]));
            int mealIndex = mealPeriodIndex(hour);
            mealOrders[mealIndex] += orders[hour];
            mealAmounts[mealIndex] = mealAmounts[mealIndex].add(amounts[hour]);
            mealQuantities[mealIndex] += quantities[hour];
        }

        List<AdminHourlyDistributionVO.MealPeriodRow> mealRows = new ArrayList<>(MEAL_PERIODS.length);
        for (int index = 0; index < MEAL_PERIODS.length; index++) {
            mealRows.add(new AdminHourlyDistributionVO.MealPeriodRow(MEAL_PERIODS[index][0], MEAL_PERIODS[index][1],
                    mealOrders[index], mealAmounts[index], mealQuantities[index]));
        }
        return new AdminHourlyDistributionVO(from, to, hours, mealRows);
    }

    /**
     * 判断区间能否走预聚合；覆盖判断异常时回退实时明细。
     *
     * @param from 区间起点
     * @param to   区间终点
     * @return true 表示可走预聚合
     */
    private boolean covered(LocalDateTime from, LocalDateTime to) {
        try {
            return aggregation.isCovered(from, to);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /**
     * 把小时映射到餐次下标。
     *
     * <p>早餐 5-9 点、午餐 10-13 点、晚餐 16-20 点，其余归入其他时段。</p>
     *
     * @param hour 小时（0-23）
     * @return 餐次下标，与 {@link #MEAL_PERIODS} 顺序一致
     */
    static int mealPeriodIndex(int hour) {
        if (hour >= 5 && hour < 10) {
            return 0;
        }
        if (hour >= 10 && hour < 14) {
            return 1;
        }
        if (hour >= 16 && hour < 21) {
            return 2;
        }
        return 3;
    }
}
