package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.statistics.mapper.FavoriteRankingMapper;
import com.hbue.ordering.statistics.model.FavoriteRankingRow;
import com.hbue.ordering.statistics.service.FavoriteRankingService;
import com.hbue.ordering.statistics.vo.FavoriteRankingVO;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoField;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 学生端菜品收藏榜查询实现。
 *
 * <p>总榜读取当前状态投影（active=1 行数即净收藏人数）；月榜/周榜读取事件事实表，
 * 按 {@code changed_at} 落入 Asia/Shanghai 自然月或 ISO 自然周区间去重计数。
 * 一期直接查询 MySQL 即权威，不使用 Redis 缓存，避免缓存与事实对账复杂度。</p>
 */
@Service
public class FavoriteRankingServiceImpl implements FavoriteRankingService {

    /**
     * 榜单周期：收藏总榜（当前净收藏人数）。
     */
    private static final String PERIOD_ALL = "ALL";

    /**
     * 榜单周期：收藏月榜（本月新增收藏去重人数）。
     */
    private static final String PERIOD_MONTH = "MONTH";

    /**
     * 榜单周期：收藏周榜（本周新增收藏去重人数）。
     */
    private static final String PERIOD_WEEK = "WEEK";

    /**
     * 总榜周期键固定值。
     */
    private static final String PERIOD_KEY_ALL = "ALLTIME";

    /**
     * 榜单条数下限。
     */
    private static final int MIN_RANKING_LIMIT = 1;

    /**
     * 榜单条数上限，与销量榜保持一致。
     */
    private static final int MAX_RANKING_LIMIT = 100;

    /**
     * 业务时区固定为 Asia/Shanghai，不受主机默认时区影响。
     */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 收藏榜数据访问层。
     */
    private final FavoriteRankingMapper mapper;

    /**
     * 注入收藏榜 Mapper。
     *
     * @param mapper 收藏榜数据访问层
     */
    public FavoriteRankingServiceImpl(FavoriteRankingMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 查询收藏榜：统一校验条数与周期后按周期路由到对应聚合 SQL。
     *
     * <p>非法周期直接返回 400，不静默降级为总榜；limit 越界同样返回 400。</p>
     *
     * @param limit  返回条数，范围 1 至 100
     * @param period 周期 ALL / MONTH / WEEK，忽略大小写与首尾空白，缺省为 ALL
     * @return 收藏榜响应
     */
    @Override
    public FavoriteRankingVO listRanking(int limit, String period) {
        if (limit < MIN_RANKING_LIMIT || limit > MAX_RANKING_LIMIT) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "榜单数量应在 1 到 100 之间");
        }
        String normalized = period == null || period.isBlank()
                ? PERIOD_ALL : period.trim().toUpperCase(Locale.ROOT);
        ZonedDateTime now = ZonedDateTime.now(BUSINESS_ZONE);
        List<FavoriteRankingRow> rows;
        String periodKey;
        LocalDateTime latest;
        if (PERIOD_ALL.equals(normalized)) {
            // 总榜读当前状态投影，active=1 的行数即净收藏人数。
            periodKey = PERIOD_KEY_ALL;
            rows = mapper.listAllRanking(limit);
            latest = mapper.selectLatestStateUpdatedAt();
        } else if (PERIOD_MONTH.equals(normalized)) {
            // 月榜读本月新增收藏事实，同一用户同菜品同月按 user_hash 去重。
            PeriodWindow window = monthWindow(now);
            periodKey = window.periodKey();
            rows = mapper.listPeriodRanking(window.start(), window.end(), limit);
            latest = mapper.selectLatestEventCreatedAt(window.start(), window.end());
        } else if (PERIOD_WEEK.equals(normalized)) {
            // 周榜读本周（ISO 周一至周日）新增收藏事实，跨年周取 ISO 周所属年份。
            PeriodWindow window = weekWindow(now);
            periodKey = window.periodKey();
            rows = mapper.listPeriodRanking(window.start(), window.end(), limit);
            latest = mapper.selectLatestEventCreatedAt(window.start(), window.end());
        } else {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "榜单周期仅支持 ALL、MONTH 或 WEEK");
        }
        List<FavoriteRankingVO.Item> items = new ArrayList<>(rows.size());
        int rank = 1;
        for (FavoriteRankingRow row : rows) {
            long count = row.getFavoriteCount() == null ? 0L : row.getFavoriteCount();
            items.add(new FavoriteRankingVO.Item(rank++, row.getProductId(), count));
        }
        return new FavoriteRankingVO(normalized, periodKey, formatUpdatedAt(latest), items);
    }

    /**
     * 计算当前自然月区间与周期键，按 Asia/Shanghai 本地时间左闭右开。
     *
     * @param now 当前业务时区时间
     * @return 周期键 YYYY-MM 与区间 [月初 00:00, 次月初 00:00)
     */
    public static PeriodWindow monthWindow(ZonedDateTime now) {
        ZonedDateTime shanghai = now.withZoneSameInstant(BUSINESS_ZONE);
        YearMonth month = YearMonth.from(shanghai);
        LocalDateTime start = month.atDay(1).atStartOfDay();
        LocalDateTime end = month.plusMonths(1).atDay(1).atStartOfDay();
        return new PeriodWindow(month.toString(), start, end);
    }

    /**
     * 计算当前 ISO 自然周区间与周期键（周一 00:00 至下周一 00:00）。
     *
     * <p>使用 {@link ChronoField#DAY_OF_WEEK} 计算周一偏移（ISO 口径周一为 1、周日为 7），
     * 避免主机默认时区与周起始日影响；跨年周取 ISO 周所属年份（例如 2027-01-01 归属 2026-W53）。</p>
     *
     * @param now 当前业务时区时间
     * @return 周期键 YYYY-Www 与区间 [周一 00:00, 下周一 00:00)
     */
    public static PeriodWindow weekWindow(ZonedDateTime now) {
        ZonedDateTime shanghai = now.withZoneSameInstant(BUSINESS_ZONE);
        LocalDate date = shanghai.toLocalDate();
        int dayOfWeek = date.get(ChronoField.DAY_OF_WEEK);
        LocalDate monday = date.minusDays(dayOfWeek - 1L);
        int weekBasedYear = date.get(IsoFields.WEEK_BASED_YEAR);
        int weekOfYear = date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        String periodKey = String.format("%04d-W%02d", weekBasedYear, weekOfYear);
        LocalDateTime start = monday.atStartOfDay();
        LocalDateTime end = monday.plusWeeks(1).atStartOfDay();
        return new PeriodWindow(periodKey, start, end);
    }

    /**
     * 把数据库中的业务时间（Asia/Shanghai 本地时间）格式化为 UTC ISO 字符串；空榜取当前时间。
     *
     * @param latest 最近数据更新时间，可为 null
     * @return UTC ISO 时间字符串
     */
    private static String formatUpdatedAt(LocalDateTime latest) {
        if (latest == null) {
            return Instant.now().toString();
        }
        return latest.atZone(BUSINESS_ZONE).toInstant().toString();
    }

    /**
     * 周期区间描述：周期键与左闭右开时间区间。
     *
     * @param periodKey 周期键：MONTH 为 YYYY-MM，WEEK 为 YYYY-Www
     * @param start     区间起点（含）
     * @param end       区间终点（不含）
     */
    public record PeriodWindow(String periodKey, LocalDateTime start, LocalDateTime end) {
    }
}
