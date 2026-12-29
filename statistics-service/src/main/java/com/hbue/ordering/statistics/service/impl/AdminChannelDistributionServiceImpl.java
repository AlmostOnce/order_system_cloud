package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.AdminSalesReportMapper;
import com.hbue.ordering.statistics.model.ChannelSalesAggregate;
import com.hbue.ordering.statistics.service.AdminChannelDistributionService;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import com.hbue.ordering.statistics.vo.AdminChannelDistributionVO;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端支付渠道分布业务实现。
 *
 * <p>金额与份数分两条查询执行后按渠道编码合并，避免事件头与明细连接导致金额和订单数翻倍；
 * 无渠道或渠道为空的历史记录统一归入 {@code UNKNOWN}。占比按销售额计算并保留两位小数，
 * 总销售额为 0 时占比统一返回 0.00，不产生除零异常。</p>
 *
 * <p>范围解析、区间校验（实时聚合上限 366 天，预聚合覆盖时放宽至 1096 天）与名称无关的纯聚合
 * 复用 {@link AdminReportSupport}，保证与经营报表、菜品排行、时段分布采用同一套 fail-closed 数据范围规则。
 * 区间被预聚合物化覆盖时读取预聚合行、否则回退实时明细，结果按范围指纹与请求参数写入短时缓存。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Service
public class AdminChannelDistributionServiceImpl implements AdminChannelDistributionService {

    /**
     * 无渠道记录归入的固定编码。
     */
    static final String UNKNOWN_CHANNEL = "UNKNOWN";

    /**
     * 占比计算基数：百分比。
     */
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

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
    public AdminChannelDistributionServiceImpl(AdminSalesReportMapper reportMapper,
                                               AdminReportSupport support,
                                               StatisticsPreAggregationService aggregation,
                                               AdminReportCacheService cache) {
        this.reportMapper = reportMapper;
        this.support = support;
        this.aggregation = aggregation;
        this.cache = cache;
    }

    /**
     * 查询区间内的支付渠道分布。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；必须落在操作者范围内
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 渠道分布；范围内无数据时返回空渠道列表与零合计
     */
    @Override
    public AdminChannelDistributionVO distribution(Long operatorId, Long windowId, Long restaurantId,
                                                   LocalDateTime from, LocalDateTime to) {
        support.requireFixedRange(operatorId, from, to, AdminReportSupport.MAX_FIXED_RANGE_DAYS);
        ResolvedScope scope = support.resolveScope(operatorId, windowId, restaurantId);
        String cacheKey = cache.key("channel-distribution", AdminReportSupport.scopeFingerprint(scope), from, to);
        AdminChannelDistributionVO cached = cache.get(cacheKey, AdminChannelDistributionVO.class);
        if (cached != null) {
            return cached;
        }
        AdminChannelDistributionVO result = compute(scope, from, to);
        cache.put(cacheKey, result);
        return result;
    }

    /**
     * 计算渠道分布；区间被预聚合覆盖时读取预聚合行，否则回退实时明细聚合。
     *
     * @param scope 已解析的数据范围
     * @param from  区间起点（含）
     * @param to    区间终点（不含）
     * @return 渠道分布
     */
    private AdminChannelDistributionVO compute(ResolvedScope scope, LocalDateTime from, LocalDateTime to) {
        List<Long> queryWindowIds = scope.queryWindowIds();
        if (queryWindowIds != null && queryWindowIds.isEmpty()) {
            return new AdminChannelDistributionVO(from, to, scope.requestedWindowId(), List.of(),
                    0L, AdminReportSupport.zeroAmount());
        }
        boolean covered = covered(from, to);

        List<ChannelSalesAggregate> moneyRows = covered
                ? aggregation.channelSales(from, to, queryWindowIds)
                : reportMapper.selectChannelSales(from, to, queryWindowIds);
        if (moneyRows == null || moneyRows.isEmpty()) {
            return new AdminChannelDistributionVO(from, to, scope.requestedWindowId(), List.of(),
                    0L, AdminReportSupport.zeroAmount());
        }

        // 份数按渠道编码索引；金额查询已保证每个渠道一行，份数缺失的渠道按 0 处理。
        Map<String, Long> quantityByChannel = new HashMap<>();
        List<ChannelSalesAggregate> quantityRows = covered
                ? aggregation.channelQuantity(from, to, queryWindowIds)
                : reportMapper.selectChannelQuantity(from, to, queryWindowIds);
        if (quantityRows != null) {
            for (ChannelSalesAggregate row : quantityRows) {
                quantityByChannel.put(normalizeChannel(row.getChannelCode()),
                        row.getPaidQuantity() == null ? 0L : row.getPaidQuantity());
            }
        }

        long totalOrders = 0L;
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (ChannelSalesAggregate row : moneyRows) {
            totalOrders += row.getOrderCount() == null ? 0L : row.getOrderCount();
            totalAmount = totalAmount.add(row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount());
        }

        List<AdminChannelDistributionVO.ChannelRow> channels = new ArrayList<>(moneyRows.size());
        for (ChannelSalesAggregate row : moneyRows) {
            String channel = normalizeChannel(row.getChannelCode());
            long orders = row.getOrderCount() == null ? 0L : row.getOrderCount();
            BigDecimal amount = row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount();
            channels.add(new AdminChannelDistributionVO.ChannelRow(channel, orders, amount,
                    quantityByChannel.getOrDefault(channel, 0L), share(amount, totalAmount)));
        }
        return new AdminChannelDistributionVO(from, to, scope.requestedWindowId(), channels,
                totalOrders, totalAmount.setScale(2, RoundingMode.HALF_UP));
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
     * 归一化渠道编码：空值或空白统一归入 UNKNOWN，其余去空白后原样返回。
     *
     * @param channelCode 查询结果中的渠道编码
     * @return 对外展示的渠道编码
     */
    static String normalizeChannel(String channelCode) {
        if (channelCode == null || channelCode.isBlank()) {
            return UNKNOWN_CHANNEL;
        }
        return channelCode.trim();
    }

    /**
     * 计算销售额占比（百分比，两位小数）。
     *
     * <p>总销售额为 0 或负数时返回 0.00，避免除零与无意义的负占比。</p>
     *
     * @param amount     该渠道销售额
     * @param totalAmount 区间总销售额
     * @return 两位小数的百分比
     */
    static BigDecimal share(BigDecimal amount, BigDecimal totalAmount) {
        if (totalAmount == null || totalAmount.signum() <= 0) {
            return AdminReportSupport.zeroAmount();
        }
        BigDecimal safeAmount = amount == null ? BigDecimal.ZERO : amount;
        return safeAmount.multiply(HUNDRED).divide(totalAmount, 2, RoundingMode.HALF_UP);
    }
}
