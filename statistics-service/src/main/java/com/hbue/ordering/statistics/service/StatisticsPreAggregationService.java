package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.model.ChannelSalesAggregate;
import com.hbue.ordering.statistics.model.HourlySalesAggregate;
import com.hbue.ordering.statistics.model.ProductSalesAggregate;
import com.hbue.ordering.statistics.model.ProductWindowKey;
import com.hbue.ordering.statistics.model.RefundSalesAggregate;
import com.hbue.ordering.statistics.model.SalesTrendPointDO;
import com.hbue.ordering.statistics.model.WindowSalesAggregate;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端报表预聚合查询服务。
 *
 * <p>职责是把「请求区间是否已被预聚合物化覆盖」的判断，以及覆盖后的预聚合读取，
 * 集中在一处，供经营报表、概览、菜品排行、时段分布与渠道分布复用。未被覆盖、
 * 区间端点不是自然日零点或尚未完成物化时，调用方必须回退到实时明细聚合，
 * 因此本服务的读取方法只允许在 {@link #isCovered(LocalDateTime, LocalDateTime)} 为 true 时调用，
 * 否则抛出 {@link IllegalStateException} 暴露调用错误，绝不静默返回空数据冒充零值。</p>
 *
 * <p>预聚合只是派生读模型：事实仍以统计事实表为准，所有数据可由定时任务或重建脚本重算；
 * 金额、份数、退款与渠道口径与实时查询完全一致。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public interface StatisticsPreAggregationService {

    /**
     * 判断请求区间能否走预聚合。
     *
     * <p>必须同时满足：起止时间都是自然日零点、区间非空、元数据存在且区间完全落在
     * 已完整物化的自然日闭区间 {@code [firstMaterializedDate, lastMaterializedDate]} 内。</p>
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return true 表示可走预聚合；false 表示必须回退实时明细
     */
    boolean isCovered(LocalDateTime from, LocalDateTime to);

    /**
     * 计算请求区间可用的预聚合粒度。
     *
     * <p>区间按自然月对齐（起止都是某月 1 日零点）时返回 {@link Granularity#MONTH}，
     * 其余已覆盖区间返回 {@link Granularity#DAY}；未覆盖返回 {@link Granularity#NONE}。</p>
     *
     * @param from 区间起点（含）
     * @param to   区间终点（不含）
     * @return 预聚合粒度
     */
    Granularity granularity(LocalDateTime from, LocalDateTime to);

    /**
     * 按档口读取预聚合的订单数与应付金额。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个档口的订单数与金额
     */
    List<WindowSalesAggregate> salesByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 按档口读取预聚合的原始购买份数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个档口的份数
     */
    List<WindowSalesAggregate> quantityByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 按档口读取预聚合的退款金额与退款订单数。
     *
     * <p>返回的退款订单数是各周期去重订单数的合计，跨周期区间不精确；
     * 报表区间退款订单数由调用方用退款事实表重新计算。</p>
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个档口的退款金额与退款订单数
     */
    List<RefundSalesAggregate> refundByWindow(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 读取预聚合的流水趋势。
     *
     * <p>HOUR 粒度从日时段表按自然日与小时聚合，其余粒度从日销售表按日期格式白名单聚合；
     * 即使区间按月对齐也固定使用日行，保证日/周/月/年趋势点精确。</p>
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @param bucketKey 已归一化的趋势粒度
     * @param pattern   MySQL DATE_FORMAT 白名单格式
     * @return 流水趋势点
     */
    List<SalesTrendPointDO> salesTrend(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                       String bucketKey, String pattern);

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
    List<SalesTrendPointDO> quantityTrend(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                          String bucketKey, String pattern);

    /**
     * 按小时读取预聚合的订单数与应付金额。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每小时订单数与金额
     */
    List<HourlySalesAggregate> salesByHour(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 按小时读取预聚合的原始购买份数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每小时份数
     */
    List<HourlySalesAggregate> quantityByHour(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 按支付渠道读取预聚合的订单数与应付金额。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个渠道的订单数与金额
     */
    List<ChannelSalesAggregate> channelSales(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 按支付渠道读取预聚合的原始购买份数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 每个渠道的份数
     */
    List<ChannelSalesAggregate> channelQuantity(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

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
    List<ProductSalesAggregate> productRanking(LocalDateTime from, LocalDateTime to, List<Long> windowIds,
                                               int limit, boolean sortByAmount);

    /**
     * 读取预聚合区间内缺少行金额的明细条数。
     *
     * @param from      区间起点（含）
     * @param to        区间终点（不含）
     * @param windowIds 档口集合；null 表示全平台
     * @return 缺失条数
     */
    Long missingLineAmount(LocalDateTime from, LocalDateTime to, List<Long> windowIds);

    /**
     * 读取预聚合区间内指定组合的最新菜名快照。
     *
     * @param from  区间起点（含）
     * @param to    区间终点（不含）
     * @param pairs 档口与菜品组合，非空
     * @return 每个组合的最新菜名
     */
    List<ProductSalesAggregate> latestProductNames(LocalDateTime from, LocalDateTime to,
                                                   List<ProductWindowKey> pairs);

    /**
     * 预聚合粒度。
     */
    enum Granularity {

        /**
         * 区间已按自然日覆盖，读取 DAY 行。
         */
        DAY,

        /**
         * 区间按自然月对齐且已覆盖，可读取 MONTH 行。
         */
        MONTH,

        /**
         * 区间未被预聚合覆盖，必须回退实时明细聚合。
         */
        NONE
    }
}
