package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.statistics.mapper.FavoriteRankingMapper;
import com.hbue.ordering.statistics.model.FavoriteEventDO;
import com.hbue.ordering.statistics.model.FavoriteRankingRow;
import com.hbue.ordering.statistics.model.FavoriteStateDO;
import com.hbue.ordering.statistics.vo.FavoriteRankingVO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 收藏榜查询服务与用户哈希计算的单元测试。
 *
 * <p>使用内存假 Mapper 验证参数边界、周期路由、名次连续装配与空榜更新时间，
 * 以及 HMAC 哈希的确定性与隐私边界；不启动 Spring 容器、不连接数据库。</p>
 */
class FavoriteRankingServiceImplTest {

    /**
     * 内存假 Mapper：按预设返回聚合行并记录最近一次查询参数。
     */
    private static final class FakeMapper implements FavoriteRankingMapper {
        /**
         * 聚合返回行。
         */
        private List<FavoriteRankingRow> rows = new ArrayList<>();
        /**
         * 最近更新时间。
         */
        private LocalDateTime latest;
        /**
         * 最近一次周期查询的起点。
         */
        private LocalDateTime lastStart;
        /**
         * 最近一次周期查询的终点。
         */
        private LocalDateTime lastEnd;
        /**
         * 是否调用了总榜查询。
         */
        private boolean allCalled;

        @Override
        public int insertEventIfAbsent(FavoriteEventDO event) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FavoriteEventDO selectEventByEventId(String eventId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FavoriteEventDO selectEventBySourceVersion(long sourceVersion) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int upsertStateIfNewer(FavoriteStateDO state) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<FavoriteRankingRow> listAllRanking(int limit) {
            allCalled = true;
            return rows.size() > limit ? rows.subList(0, limit) : rows;
        }

        @Override
        public List<FavoriteRankingRow> listPeriodRanking(LocalDateTime start, LocalDateTime end, int limit) {
            lastStart = start;
            lastEnd = end;
            return rows.size() > limit ? rows.subList(0, limit) : rows;
        }

        @Override
        public LocalDateTime selectLatestStateUpdatedAt() {
            return latest;
        }

        @Override
        public LocalDateTime selectLatestEventCreatedAt(LocalDateTime start, LocalDateTime end) {
            return latest;
        }
    }

    /**
     * 构造一条聚合行。
     *
     * @param productId     菜品编号
     * @param favoriteCount 收藏人数
     * @return 聚合行
     */
    private static FavoriteRankingRow row(long productId, long favoriteCount) {
        FavoriteRankingRow row = new FavoriteRankingRow();
        row.setProductId(productId);
        row.setFavoriteCount(favoriteCount);
        return row;
    }

    /**
     * 总榜装配：周期键 ALLTIME、名次从 1 连续、更新时间按 UTC ISO 输出。
     */
    @Test
    void listAllRankingAssemblesContinuousRanks() {
        FakeMapper mapper = new FakeMapper();
        mapper.rows = List.of(row(12L, 86L), row(9L, 30L));
        mapper.latest = LocalDateTime.of(2026, 12, 29, 9, 30, 0);
        FavoriteRankingServiceImpl service = new FavoriteRankingServiceImpl(mapper);

        FavoriteRankingVO result = service.listRanking(50, null);

        assertTrue(mapper.allCalled);
        assertEquals("ALL", result.period());
        assertEquals("ALLTIME", result.periodKey());
        assertEquals("2026-12-29T01:30:00Z", result.updatedAt());
        assertEquals(2, result.items().size());
        assertEquals(1, result.items().get(0).rank());
        assertEquals(12L, result.items().get(0).productId());
        assertEquals(86L, result.items().get(0).favoriteCount());
        assertEquals(2, result.items().get(1).rank());
    }

    /**
     * 月榜/周榜路由：周期参数归一化，区间按当月/当周左闭右开，空榜更新时间取当前时间。
     */
    @Test
    void listPeriodRankingRoutesMonthAndWeek() {
        FakeMapper mapper = new FakeMapper();
        FavoriteRankingServiceImpl service = new FavoriteRankingServiceImpl(mapper);

        FavoriteRankingVO month = service.listRanking(10, " month ");
        assertEquals("MONTH", month.period());
        assertEquals(7, month.periodKey().length());
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0).getDayOfMonth(), mapper.lastStart.getDayOfMonth());
        assertEquals(1, mapper.lastStart.getDayOfMonth());
        assertEquals(1, mapper.lastEnd.getDayOfMonth());
        assertEquals(0, month.items().size());
        assertTrue(month.updatedAt().endsWith("Z"));

        FavoriteRankingVO week = service.listRanking(10, "WEEK");
        assertEquals("WEEK", week.period());
        assertTrue(week.periodKey().matches("\\d{4}-W\\d{2}"));
        assertEquals(java.time.DayOfWeek.MONDAY, mapper.lastStart.getDayOfWeek());
        assertEquals(0, mapper.lastStart.getHour());
        assertEquals(java.time.DayOfWeek.MONDAY, mapper.lastEnd.getDayOfWeek());
    }

    /**
     * 条数越界与非法周期返回 400 业务异常，不静默降级为总榜。
     */
    @Test
    void invalidLimitAndPeriodAreRejected() {
        FavoriteRankingServiceImpl service = new FavoriteRankingServiceImpl(new FakeMapper());

        BusinessException limitLow = assertThrows(BusinessException.class, () -> service.listRanking(0, "ALL"));
        assertEquals("榜单数量应在 1 到 100 之间", limitLow.getMessage());
        BusinessException limitHigh = assertThrows(BusinessException.class, () -> service.listRanking(101, "ALL"));
        assertEquals("榜单数量应在 1 到 100 之间", limitHigh.getMessage());
        BusinessException period = assertThrows(BusinessException.class, () -> service.listRanking(50, "DAY"));
        assertEquals("榜单周期仅支持 ALL、MONTH 或 WEEK", period.getMessage());
    }

    /**
     * HMAC 哈希确定性、不同用户不同哈希、输出 64 位小写十六进制且不包含明文用户编号。
     */
    @Test
    void userHashIsDeterministicAndPrivate() {
        String first = FavoriteProjectionServiceImpl.hashUser(10086L, "secret-a");
        String second = FavoriteProjectionServiceImpl.hashUser(10086L, "secret-a");
        String otherUser = FavoriteProjectionServiceImpl.hashUser(10087L, "secret-a");
        String otherSecret = FavoriteProjectionServiceImpl.hashUser(10086L, "secret-b");

        assertEquals(first, second);
        assertEquals(64, first.length());
        assertTrue(first.matches("[0-9a-f]{64}"));
        assertTrue(!first.equals(otherUser));
        assertTrue(!first.equals(otherSecret));
        assertTrue(!first.contains("10086"));
    }
}
