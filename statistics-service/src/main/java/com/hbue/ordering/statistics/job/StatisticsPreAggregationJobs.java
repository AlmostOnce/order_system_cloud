package com.hbue.ordering.statistics.job;

import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.statistics.mapper.StatisticsPreAggregationMapper;
import com.hbue.ordering.statistics.model.PreAggMetaDO;
import com.hbue.ordering.statistics.model.PreAggReconcileRow;
import com.hbue.ordering.statistics.service.impl.AdminReportCacheService;
import com.hbue.ordering.statistics.service.impl.StatisticsPreAggregationWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 管理端报表预聚合定时任务。
 *
 * <p>包含四类任务，全部通过 {@link ScheduledTaskLock} 做多实例互斥，抢不到租约的实例直接跳过本轮：</p>
 * <ol>
 *   <li><b>历史回填</b>（{@link #backfill()}）：物化元数据尚未建立时，从事实表最早日期开始分批物化
 *       已结束的自然日，直到追上昨天；完成后写入物化范围，之后由增量任务接管。</li>
 *   <li><b>按日增量</b>（{@link #incremental()}）：从已物化最晚日期的次日开始，逐日物化到昨天；
 *       每轮最多处理 31 天（{@link #MAX_INCREMENTAL_DAYS}），避免单轮占用租约过久。</li>
 *   <li><b>近端重建</b>（{@link #rebuildRecent()}）：周期性重算最近若干天及所属完整月份，
 *       吸收 MQ 重试/死信重投导致的迟到事实，以及人工修复后的数据变化。</li>
 *   <li><b>事实对账</b>（{@link #reconcile()}）：对比最近若干天事实表与预聚合表的按日汇总，
 *       发现差异时记录告警日志、重算差异日期及所属完整月份并递增预聚合版本。</li>
 * </ol>
 *
 * <p>失败行为：单个自然日物化在独立事务内完成，失败回滚且不推进元数据，下一轮从同一日期重试；
 * 任务异常只记录日志不向外抛出，避免调度线程被异常中断。所有任务只物化已结束的自然日
 * （业务时区 UTC+8 的昨天及以前），当天未完结数据始终由实时明细查询承担。</p>
 *
 * <p>缓存失效：历史回填、增量、近端重建与对账修复成功后都会递增预聚合版本并调用报表缓存失效，
 * 使基于旧预聚合结果的短时缓存立即作废。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Component
@ConditionalOnProperty(name = "statistics.aggregation.enabled", havingValue = "true", matchIfMissing = true)
public class StatisticsPreAggregationJobs {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(StatisticsPreAggregationJobs.class);

    /**
     * 业务时区固定为东八区，与数据库会话时区、统计口径文档保持一致。
     */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 增量任务每轮最多物化的自然日数。
     */
    private static final int MAX_INCREMENTAL_DAYS = 31;

    /**
     * 历史回填任务每轮最多物化的自然日数。
     */
    private static final int MAX_BACKFILL_DAYS = 366;

    /**
     * 增量任务分布式租约时长；需大于一轮最多 31 天物化的最长耗时。
     */
    private static final Duration INCREMENTAL_LEASE = Duration.ofMinutes(10);

    /**
     * 历史回填任务分布式租约时长。
     */
    private static final Duration BACKFILL_LEASE = Duration.ofMinutes(30);

    /**
     * 近端重建任务分布式租约时长。
     */
    private static final Duration REBUILD_LEASE = Duration.ofMinutes(15);

    /**
     * 对账任务分布式租约时长。
     */
    private static final Duration RECONCILE_LEASE = Duration.ofMinutes(15);

    /**
     * 预聚合元数据与对账数据访问对象。
     */
    private final StatisticsPreAggregationMapper mapper;

    /**
     * 预聚合单日/单月物化写入器。
     */
    private final StatisticsPreAggregationWriter writer;

    /**
     * 管理端报表短时缓存。
     */
    private final AdminReportCacheService cache;

    /**
     * 定时任务分布式互斥租约。
     */
    private final ScheduledTaskLock lock;

    /**
     * 近端重建覆盖的天数（含已物化最晚日期）。
     */
    private final int rebuildDays;

    /**
     * 对账覆盖的天数（含已物化最晚日期）。
     */
    private final int reconcileDays;

    /**
     * 创建预聚合定时任务。
     *
     * @param mapper         预聚合元数据与对账 Mapper
     * @param writer         物化写入器
     * @param cache          报表短时缓存
     * @param lock           定时任务互斥租约
     * @param rebuildDays    近端重建天数，默认 3
     * @param reconcileDays  对账天数，默认 7
     */
    public StatisticsPreAggregationJobs(StatisticsPreAggregationMapper mapper,
                                        StatisticsPreAggregationWriter writer,
                                        AdminReportCacheService cache,
                                        ScheduledTaskLock lock,
                                        @Value("${statistics.aggregation.rebuild-days:3}") int rebuildDays,
                                        @Value("${statistics.aggregation.reconcile-days:7}") int reconcileDays) {
        this.mapper = mapper;
        this.writer = writer;
        this.cache = cache;
        this.lock = lock;
        this.rebuildDays = Math.max(1, rebuildDays);
        this.reconcileDays = Math.max(1, reconcileDays);
    }

    /**
     * 按日增量物化：从已物化最晚日期次日开始，逐日推进到昨天。
     *
     * <p>元数据尚未建立时直接返回，交由历史回填任务初始化；已追平昨天时也直接返回，
     * 避免空转写库。</p>
     */
    @Scheduled(initialDelayString = "${statistics.aggregation.initial-delay-ms:60000}",
            fixedDelayString = "${statistics.aggregation.incremental-delay-ms:600000}")
    public void incremental() {
        try (ScheduledTaskLock.Lease lease = lock.tryAcquire("statistics:aggregation:incremental", INCREMENTAL_LEASE)) {
            if (lease == null) {
                return;
            }
            runIncremental();
        } catch (RuntimeException exception) {
            log.error("统计预聚合增量物化任务失败，等待下一轮从失败日期重试", exception);
        }
    }

    /**
     * 历史回填：物化元数据尚未建立时，从事实表最早日期起分批物化已结束的自然日。
     */
    @Scheduled(initialDelayString = "${statistics.aggregation.backfill-initial-delay-ms:30000}",
            fixedDelayString = "${statistics.aggregation.backfill-delay-ms:21600000}")
    public void backfill() {
        try (ScheduledTaskLock.Lease lease = lock.tryAcquire("statistics:aggregation:backfill", BACKFILL_LEASE)) {
            if (lease == null) {
                return;
            }
            runBackfill();
        } catch (RuntimeException exception) {
            log.error("统计预聚合历史回填任务失败，等待下一轮重试", exception);
        }
    }

    /**
     * 近端重建：重算最近若干已物化日期及所属完整月份，吸收迟到事实与人工修复。
     */
    @Scheduled(initialDelayString = "${statistics.aggregation.rebuild-initial-delay-ms:300000}",
            fixedDelayString = "${statistics.aggregation.rebuild-delay-ms:86400000}")
    public void rebuildRecent() {
        try (ScheduledTaskLock.Lease lease = lock.tryAcquire("statistics:aggregation:rebuild", REBUILD_LEASE)) {
            if (lease == null) {
                return;
            }
            runRebuildRecent();
        } catch (RuntimeException exception) {
            log.error("统计预聚合近端重建任务失败，等待下一轮重试", exception);
        }
    }

    /**
     * 事实对账：按日对比事实表与预聚合表，发现差异记录告警并重算差异日期。
     */
    @Scheduled(initialDelayString = "${statistics.aggregation.reconcile-initial-delay-ms:600000}",
            fixedDelayString = "${statistics.aggregation.reconcile-delay-ms:3600000}")
    public void reconcile() {
        try (ScheduledTaskLock.Lease lease = lock.tryAcquire("statistics:aggregation:reconcile", RECONCILE_LEASE)) {
            if (lease == null) {
                return;
            }
            runReconcile();
        } catch (RuntimeException exception) {
            log.error("统计预聚合对账任务失败，等待下一轮重试", exception);
        }
    }

    /**
     * 执行增量物化逻辑。
     */
    private void runIncremental() {
        PreAggMetaDO meta = mapper.selectMeta();
        if (meta == null || meta.getLastMaterializedDate() == null) {
            // 尚未完成历史回填，增量任务无事可做。
            return;
        }
        LocalDate yesterday = LocalDate.now(BUSINESS_ZONE).minusDays(1);
        LocalDate start = meta.getLastMaterializedDate().plusDays(1);
        if (start.isAfter(yesterday)) {
            return;
        }
        LocalDate end = earlier(yesterday, start.plusDays(MAX_INCREMENTAL_DAYS - 1L));
        materializeRange(start, end, end);
        // 只有整批物化成功后才推进元数据；中途失败时本轮不推进，下一轮幂等重做。
        mapper.advanceMeta(start, end);
        cache.invalidate();
        log.info("统计预聚合增量物化完成 start={} end={}", start, end);
    }

    /**
     * 执行历史回填逻辑。
     */
    private void runBackfill() {
        PreAggMetaDO meta = mapper.selectMeta();
        LocalDate yesterday = LocalDate.now(BUSINESS_ZONE).minusDays(1);
        if (meta != null && meta.getLastMaterializedDate() != null) {
            // 已有物化进度，后续日期由增量任务负责，避免与增量任务重复推进。
            return;
        }
        LocalDate earliest = mapper.selectEarliestFactDate();
        if (earliest == null || earliest.isAfter(yesterday)) {
            // 没有任何已结束的事实日时保持元数据为空，报表继续走实时明细。
            return;
        }
        LocalDate end = earlier(yesterday, earliest.plusDays(MAX_BACKFILL_DAYS - 1L));
        materializeRange(earliest, end, end);
        mapper.advanceMeta(earliest, end);
        cache.invalidate();
        log.info("统计预聚合历史回填完成 start={} end={}", earliest, end);
    }

    /**
     * 执行近端重建逻辑。
     */
    private void runRebuildRecent() {
        PreAggMetaDO meta = mapper.selectMeta();
        if (meta == null || meta.getFirstMaterializedDate() == null || meta.getLastMaterializedDate() == null) {
            return;
        }
        LocalDate end = meta.getLastMaterializedDate();
        LocalDate start = end.minusDays(rebuildDays - 1L);
        if (start.isBefore(meta.getFirstMaterializedDate())) {
            start = meta.getFirstMaterializedDate();
        }
        if (start.isAfter(end)) {
            return;
        }
        materializeRange(start, end, end);
        mapper.bumpVersion();
        cache.invalidate();
        log.info("统计预聚合近端重建完成 start={} end={} days={}", start, end, rebuildDays);
    }

    /**
     * 执行对账逻辑：比较最近若干天事实侧与预聚合侧按日汇总，发现差异则告警并修复。
     */
    private void runReconcile() {
        PreAggMetaDO meta = mapper.selectMeta();
        if (meta == null || meta.getFirstMaterializedDate() == null || meta.getLastMaterializedDate() == null) {
            return;
        }
        LocalDate end = meta.getLastMaterializedDate();
        LocalDate start = end.minusDays(reconcileDays - 1L);
        if (start.isBefore(meta.getFirstMaterializedDate())) {
            start = meta.getFirstMaterializedDate();
        }
        if (start.isAfter(end)) {
            return;
        }
        List<String> diffs = reconcileRange(start, end);
        mapper.updateReconcileResult(LocalDateTime.now(BUSINESS_ZONE), diffs.size());
        if (diffs.isEmpty()) {
            log.info("统计预聚合对账通过 start={} end={}", start, end);
            return;
        }
        // 对账差异属于数据一致性告警：先完整记录差异项，再自动重算差异日期并刷新缓存版本。
        log.error("统计预聚合对账发现差异 start={} end={} diffCount={} diffs={}", start, end, diffs.size(), diffs);
        Set<LocalDate> badDays = new TreeSet<>();
        for (String diff : diffs) {
            int separator = diff.indexOf(':');
            if (separator > 0) {
                badDays.add(LocalDate.parse(diff.substring(0, separator)));
            }
        }
        for (LocalDate day : badDays) {
            writer.materializeDay(day);
        }
        Set<YearMonth> months = new TreeSet<>();
        for (LocalDate day : badDays) {
            YearMonth month = YearMonth.from(day);
            if (!month.atEndOfMonth().isAfter(end)) {
                months.add(month);
            }
        }
        for (YearMonth month : months) {
            writer.materializeMonth(month);
        }
        mapper.bumpVersion();
        cache.invalidate();
        log.error("统计预聚合对账差异已重算 days={} months={}", badDays, months);
    }

    /**
     * 物化闭区间内的每一天，并在所属自然月完整已物化后重算月行。
     *
     * <p>逐日物化在各自事务中完成；如果某一天失败，异常向上抛出，调用方不会推进元数据，
     * 下一轮从同一批次起点重做（重复物化幂等）。月行只在自然月末日不晚于 {@code coveredEnd}
     * 时重算，避免把尚未完结的自然月写进月表被误当成整月数据。</p>
     *
     * @param start      起始自然日（含）
     * @param end        结束自然日（含）
     * @param coveredEnd 本次成功后已完整物化的最晚自然日
     */
    private void materializeRange(LocalDate start, LocalDate end, LocalDate coveredEnd) {
        Set<YearMonth> touchedMonths = new TreeSet<>();
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            writer.materializeDay(day);
            touchedMonths.add(YearMonth.from(day));
        }
        for (YearMonth month : touchedMonths) {
            if (!month.atEndOfMonth().isAfter(coveredEnd)) {
                writer.materializeMonth(month);
            }
        }
    }

    /**
     * 对账一个闭区间，返回差异描述列表。
     *
     * @param start 起始自然日（含）
     * @param end   结束自然日（含）
     * @return 差异项列表；空列表表示一致
     */
    private List<String> reconcileRange(LocalDate start, LocalDate end) {
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = end.plusDays(1).atStartOfDay();
        String fromKey = start.toString();
        String toKey = end.plusDays(1).toString();

        Map<String, PreAggReconcileRow> factPay = index(mapper.selectFactPayByDay(from, to));
        Map<String, PreAggReconcileRow> factQuantity = index(mapper.selectFactQuantityByDay(from, to));
        Map<String, PreAggReconcileRow> factRefund = index(mapper.selectFactRefundByDay(from, to));
        Map<String, PreAggReconcileRow> aggSales = index(mapper.selectPreAggSalesByDay(fromKey, toKey));
        Map<String, PreAggReconcileRow> aggHourly = index(mapper.selectPreAggHourlyByDay(fromKey, toKey));
        Map<String, PreAggReconcileRow> aggProduct = index(mapper.selectPreAggProductByDay(fromKey, toKey));
        Map<String, PreAggReconcileRow> aggChannel = index(mapper.selectPreAggChannelByDay(fromKey, toKey));

        List<String> diffs = new ArrayList<>();
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            String key = day.toString();
            PreAggReconcileRow pay = factPay.get(key);
            PreAggReconcileRow quantity = factQuantity.get(key);
            PreAggReconcileRow refund = factRefund.get(key);
            PreAggReconcileRow sales = aggSales.get(key);
            PreAggReconcileRow hourly = aggHourly.get(key);
            PreAggReconcileRow product = aggProduct.get(key);
            PreAggReconcileRow channel = aggChannel.get(key);

            // 销售预聚合直接对照事实：订单数、应付金额、份数、退款金额四项必须完全一致。
            compareLong(diffs, key, "orderCount", pay == null ? null : pay.getOrderCount(),
                    sales == null ? null : sales.getOrderCount());
            compareAmount(diffs, key, "grossAmount", pay == null ? null : pay.getGrossAmount(),
                    sales == null ? null : sales.getGrossAmount());
            compareLong(diffs, key, "paidQuantity", quantity == null ? null : quantity.getPaidQuantity(),
                    sales == null ? null : sales.getPaidQuantity());
            compareAmount(diffs, key, "refundAmount", refund == null ? null : refund.getRefundAmount(),
                    sales == null ? null : sales.getRefundAmount());

            // 时段与渠道维度与销售预聚合交叉校验：销售预聚合已与事实对齐，三者应完全一致。
            compareLong(diffs, key, "hourly.orderCount", sales == null ? null : sales.getOrderCount(),
                    hourly == null ? null : hourly.getOrderCount());
            compareAmount(diffs, key, "hourly.grossAmount", sales == null ? null : sales.getGrossAmount(),
                    hourly == null ? null : hourly.getGrossAmount());
            compareLong(diffs, key, "hourly.paidQuantity", sales == null ? null : sales.getPaidQuantity(),
                    hourly == null ? null : hourly.getPaidQuantity());
            compareLong(diffs, key, "channel.orderCount", sales == null ? null : sales.getOrderCount(),
                    channel == null ? null : channel.getOrderCount());
            compareAmount(diffs, key, "channel.grossAmount", sales == null ? null : sales.getGrossAmount(),
                    channel == null ? null : channel.getGrossAmount());
            compareLong(diffs, key, "channel.paidQuantity", sales == null ? null : sales.getPaidQuantity(),
                    channel == null ? null : channel.getPaidQuantity());

            // 菜品维度：份数与缺失行金额条数对照事实；行金额合计与应付金额口径不同（折扣/分摊），不做相等比较。
            compareLong(diffs, key, "product.paidQuantity", quantity == null ? null : quantity.getPaidQuantity(),
                    product == null ? null : product.getPaidQuantity());
            compareLong(diffs, key, "product.missingAmountItems",
                    quantity == null ? null : quantity.getMissingAmountItems(),
                    product == null ? null : product.getMissingAmountItems());
        }
        return diffs;
    }

    /**
     * 把按日汇总行按日期键索引。
     *
     * @param rows 查询结果
     * @return 日期键到汇总行的映射
     */
    private static Map<String, PreAggReconcileRow> index(List<PreAggReconcileRow> rows) {
        Map<String, PreAggReconcileRow> indexed = new HashMap<>();
        if (rows != null) {
            for (PreAggReconcileRow row : rows) {
                if (row != null && row.getDayKey() != null) {
                    indexed.put(row.getDayKey(), row);
                }
            }
        }
        return indexed;
    }

    /**
     * 比较整型指标；null 按 0 处理，因为查询未命中某天等同于该天没有该指标数据。
     *
     * @param diffs  差异列表，发现差异时追加描述
     * @param dayKey 自然日键
     * @param metric 指标名
     * @param fact   事实侧值
     * @param agg    预聚合侧值
     */
    private static void compareLong(List<String> diffs, String dayKey, String metric, Long fact, Long agg) {
        long left = fact == null ? 0L : fact;
        long right = agg == null ? 0L : agg;
        if (left != right) {
            diffs.add(dayKey + ":" + metric + " fact=" + left + " agg=" + right);
        }
    }

    /**
     * 比较金额指标；null 按 0.00 处理，使用数值比较忽略标度差异。
     *
     * @param diffs  差异列表，发现差异时追加描述
     * @param dayKey 自然日键
     * @param metric 指标名
     * @param fact   事实侧值
     * @param agg    预聚合侧值
     */
    private static void compareAmount(List<String> diffs, String dayKey, String metric,
                                      BigDecimal fact, BigDecimal agg) {
        BigDecimal left = fact == null ? BigDecimal.ZERO : fact;
        BigDecimal right = agg == null ? BigDecimal.ZERO : agg;
        if (left.compareTo(right) != 0) {
            diffs.add(dayKey + ":" + metric + " fact=" + left.toPlainString() + " agg=" + right.toPlainString());
        }
    }

    /**
     * 取两个日期中较早的一个。
     *
     * @param left  日期一
     * @param right 日期二
     * @return 较早日期
     */
    private static LocalDate earlier(LocalDate left, LocalDate right) {
        return left.isBefore(right) ? left : right;
    }
}
