package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.service.impl.FavoriteRankingServiceImpl.PeriodWindow;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 收藏榜自然月/ISO 自然周区间计算的单元测试。
 *
 * <p>覆盖 Asia/Shanghai 时区换算、跨月零点、跨周周一零点、跨年 ISO 周归属与左闭右开区间，
 * 不启动 Spring 容器、不连接数据库。</p>
 */
class FavoriteRankingPeriodTest {

    /**
     * 业务时区。
     */
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    /**
     * 跨月零点：UTC 12 月 31 日 16:00 已是上海 1 月 1 日 00:00，必须归入新月份。
     */
    @Test
    void monthWindowUsesShanghaiTimezone() {
        ZonedDateTime utc = ZonedDateTime.of(2026, 12, 31, 16, 0, 0, 0, ZoneId.of("UTC"));

        PeriodWindow window = FavoriteRankingServiceImpl.monthWindow(utc);

        assertEquals("2027-01", window.periodKey());
        assertEquals(LocalDateTime.of(2027, 1, 1, 0, 0), window.start());
        assertEquals(LocalDateTime.of(2027, 2, 1, 0, 0), window.end());
    }

    /**
     * 周一零点边界：周日 23:59:59 仍属上周，周一 00:00 起属新一周。
     */
    @Test
    void weekWindowStartsMondayMidnight() {
        ZonedDateTime sunday = ZonedDateTime.of(2026, 12, 27, 23, 59, 59, 0, SHANGHAI);
        PeriodWindow lastWeek = FavoriteRankingServiceImpl.weekWindow(sunday);
        assertEquals("2026-W52", lastWeek.periodKey());
        assertEquals(LocalDateTime.of(2026, 12, 21, 0, 0), lastWeek.start());
        assertEquals(LocalDateTime.of(2026, 12, 28, 0, 0), lastWeek.end());

        ZonedDateTime monday = ZonedDateTime.of(2026, 12, 28, 0, 0, 0, 0, SHANGHAI);
        PeriodWindow thisWeek = FavoriteRankingServiceImpl.weekWindow(monday);
        assertEquals("2026-W53", thisWeek.periodKey());
        assertEquals(LocalDateTime.of(2026, 12, 28, 0, 0), thisWeek.start());
        assertEquals(LocalDateTime.of(2027, 1, 4, 0, 0), thisWeek.end());
    }

    /**
     * 跨年周：2027-01-01 归属 2026-W53，而不是 2027-W01；区间与 SQL YEARWEEK(...,3) 口径一致。
     */
    @Test
    void weekWindowHandlesIsoYearBoundary() {
        ZonedDateTime newYear = ZonedDateTime.of(2027, 1, 1, 12, 0, 0, 0, SHANGHAI);

        PeriodWindow window = FavoriteRankingServiceImpl.weekWindow(newYear);

        assertEquals("2026-W53", window.periodKey());
        assertEquals(LocalDateTime.of(2026, 12, 28, 0, 0), window.start());
        assertEquals(LocalDateTime.of(2027, 1, 4, 0, 0), window.end());
    }

    /**
     * 2027-01-04 周一是 2027 第 1 周。
     */
    @Test
    void weekWindowStartsIsoYearOne() {
        ZonedDateTime firstMonday = ZonedDateTime.of(2027, 1, 4, 0, 0, 0, 0, SHANGHAI);

        PeriodWindow window = FavoriteRankingServiceImpl.weekWindow(firstMonday);

        assertEquals("2027-W01", window.periodKey());
        assertEquals(LocalDateTime.of(2027, 1, 4, 0, 0), window.start());
        assertEquals(LocalDateTime.of(2027, 1, 11, 0, 0), window.end());
    }
}
