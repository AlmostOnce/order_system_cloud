package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.StatisticsPreAggregationMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;

/**
 * 管理端报表预聚合的物化写入器。
 *
 * <p>把「按周期删除旧行 + 从事实表重算写入」封装成独立 Bean，目的是让
 * {@link Transactional} 经由 Spring 代理生效：同一个自然日或自然月的删除与重算必须
 * 在同一本地事务内完成，失败时整体回滚，绝不留下「旧行已删、新行只写了一半」的中间态。</p>
 *
 * <p>幂等性来自「先按周期删除再 upsert」：重复物化同一天/同一月结果完全一致，
 * 因此任务失败后可直接重试，也可被对账任务用来修复差异日期。物化只覆盖已结束的自然日，
 * 当天未完结数据仍由实时明细查询承担。</p>
 *
 * <p>本类只写预聚合表，不修改事实表，也不推进物化元数据；元数据由任务在物化成功后更新，
 * 保证「元数据声明已覆盖的日期一定已成功物化」。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Component
public class StatisticsPreAggregationWriter {

    /**
     * 日周期类型标识，与预聚合表 period_type 列取值一致。
     */
    public static final String PERIOD_DAY = "DAY";

    /**
     * 月周期类型标识，与预聚合表 period_type 列取值一致。
     */
    public static final String PERIOD_MONTH = "MONTH";

    /**
     * 预聚合数据访问对象。
     */
    private final StatisticsPreAggregationMapper mapper;

    /**
     * 注入预聚合 Mapper。
     *
     * @param mapper 预聚合数据访问对象
     */
    public StatisticsPreAggregationWriter(StatisticsPreAggregationMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 物化一个已结束的自然日。
     *
     * <p>事务内依次删除该日四张预聚合表的 DAY 行，再按同一时间范围从事实表重算支付、
     * 份数、退款、时段、菜品与渠道维度。日键使用 ISO 日期（YYYY-MM-DD），与 SQL 中
     * DATE_FORMAT 的输出格式一致，保证区间查询的字典序比较等价于日期比较。</p>
     *
     * @param day 要物化的自然日（业务时区，必须早于今天）
     * @throws IllegalArgumentException 日期为空时抛出，属于调用方编程错误
     */
    @Transactional
    public void materializeDay(LocalDate day) {
        if (day == null) {
            throw new IllegalArgumentException("物化日期不能为空");
        }
        String periodKey = day.toString();
        LocalDateTime from = day.atStartOfDay();
        LocalDateTime to = day.plusDays(1).atStartOfDay();

        mapper.deleteSales(PERIOD_DAY, periodKey);
        mapper.deleteHourly(PERIOD_DAY, periodKey);
        mapper.deleteProduct(PERIOD_DAY, periodKey);
        mapper.deleteChannel(PERIOD_DAY, periodKey);

        mapper.insertSalesPay(PERIOD_DAY, periodKey, from, to);
        mapper.upsertSalesQuantity(PERIOD_DAY, periodKey, from, to);
        mapper.upsertSalesRefund(PERIOD_DAY, periodKey, from, to);
        mapper.insertHourlyMoney(PERIOD_DAY, periodKey, from, to);
        mapper.upsertHourlyQuantity(PERIOD_DAY, periodKey, from, to);
        mapper.insertProduct(PERIOD_DAY, periodKey, from, to);
        mapper.insertChannelMoney(PERIOD_DAY, periodKey, from, to);
        mapper.upsertChannelQuantity(PERIOD_DAY, periodKey, from, to);
    }

    /**
     * 物化一个完整自然月。
     *
     * <p>只应由任务在该月全部日期均已物化后调用；月键为 YYYY-MM，查询侧按
     * {@code period_key >= fromKey AND period_key < toKey} 做字典序范围匹配。
     * 重算前先删除该月旧行，避免已不存在的档口或菜品残留。</p>
     *
     * @param month 要物化的自然月
     * @throws IllegalArgumentException 月份为空时抛出
     */
    @Transactional
    public void materializeMonth(YearMonth month) {
        if (month == null) {
            throw new IllegalArgumentException("物化月份不能为空");
        }
        String periodKey = month.toString();
        LocalDateTime from = month.atDay(1).atStartOfDay();
        LocalDateTime to = month.plusMonths(1).atDay(1).atStartOfDay();

        mapper.deleteSales(PERIOD_MONTH, periodKey);
        mapper.deleteHourly(PERIOD_MONTH, periodKey);
        mapper.deleteProduct(PERIOD_MONTH, periodKey);
        mapper.deleteChannel(PERIOD_MONTH, periodKey);

        mapper.insertSalesPay(PERIOD_MONTH, periodKey, from, to);
        mapper.upsertSalesQuantity(PERIOD_MONTH, periodKey, from, to);
        mapper.upsertSalesRefund(PERIOD_MONTH, periodKey, from, to);
        mapper.insertHourlyMoney(PERIOD_MONTH, periodKey, from, to);
        mapper.upsertHourlyQuantity(PERIOD_MONTH, periodKey, from, to);
        mapper.insertProduct(PERIOD_MONTH, periodKey, from, to);
        mapper.insertChannelMoney(PERIOD_MONTH, periodKey, from, to);
        mapper.upsertChannelQuantity(PERIOD_MONTH, periodKey, from, to);
    }
}
