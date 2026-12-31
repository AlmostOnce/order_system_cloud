package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.FavoriteEventExportPage.EventItem;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.FavoriteSnapshotPage.FavoriteItem;
import com.hbue.ordering.statistics.mapper.FavoriteBackfillMapper;
import com.hbue.ordering.statistics.messaging.FavoriteStatisticsMessage;
import com.hbue.ordering.statistics.model.FavoriteBackfillMetaDO;
import com.hbue.ordering.statistics.service.FavoriteProjectionService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 收藏榜历史回填编排的单元测试。
 *
 * <p>使用内存假 Mapper、假投影与假内部客户端验证：发件箱分页游标与首屏水位线固定、
 * 窗口收藏跳过、当前有效收藏快照只写状态不伪造事件、完成后重复调用不再拉取；
 * 不启动 Spring 容器、不连接数据库与用户服务。</p>
 */
class FavoriteBackfillServiceImplTest {

    /**
     * 无操作事务管理器：单元测试不连接真实数据库，仅让 TransactionTemplate 正常回调。
     */
    private static final class NoopTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }

    /**
     * 内存回填元数据 Mapper。
     */
    private static final class FakeMetaMapper implements FavoriteBackfillMapper {
        private long lastEventId = 0L;
        private boolean snapshotCompleted = false;
        private LocalDateTime completedAt = null;

        @Override
        public int insertMetaIfAbsent() {
            return 0;
        }

        @Override
        public FavoriteBackfillMetaDO selectMeta() {
            FavoriteBackfillMetaDO meta = new FavoriteBackfillMetaDO();
            meta.setMetaId(1);
            meta.setLastEventId(lastEventId);
            meta.setSnapshotCompleted(snapshotCompleted);
            meta.setBackfillCompletedAt(completedAt);
            return meta;
        }

        @Override
        public int updateLastEventId(long value) {
            lastEventId = Math.max(lastEventId, value);
            return 1;
        }

        @Override
        public int markSnapshotCompleted() {
            snapshotCompleted = true;
            return 1;
        }

        @Override
        public int markBackfillCompleted() {
            if (completedAt == null) {
                completedAt = LocalDateTime.of(2026, 12, 30, 9, 0);
            }
            return 1;
        }
    }

    /**
     * 记录投影调用次数的假投影服务。
     */
    private static final class RecordingProjection implements FavoriteProjectionService {
        private final List<FavoriteStatisticsMessage> events = new ArrayList<>();
        private final List<Long> snapshotUserIds = new ArrayList<>();
        private final List<Long> snapshotVersions = new ArrayList<>();

        @Override
        public void applyEvent(FavoriteStatisticsMessage event) {
            events.add(event);
        }

        @Override
        public void applySnapshot(Long userId, String targetType, Long targetId, Long sourceVersion,
                                  Boolean active, LocalDateTime changedAt) {
            snapshotUserIds.add(userId);
            snapshotVersions.add(sourceVersion);
        }
    }

    /**
     * 假用户服务内部客户端：返回两页事件与一页当前收藏快照，并记录调用参数。
     */
    private static final class FakeClient implements FavoriteStatisticsSourceClient {
        private final List<Long> eventAfterIds = new ArrayList<>();
        private final List<Long> eventWatermarks = new ArrayList<>();
        private int favoriteCalls = 0;

        @Override
        public ApiResponse<FavoriteEventExportPage> events(String token, long afterId, Long watermark, int limit) {
            eventAfterIds.add(afterId);
            eventWatermarks.add(watermark);
            if (afterId == 0L) {
                List<EventItem> items = List.of(
                        new EventItem(1L, 1L, "PRODUCT", 12L, true, LocalDateTime.of(2026, 12, 28, 10, 0)),
                        new EventItem(2L, 2L, "WINDOW", 5L, true, LocalDateTime.of(2026, 12, 28, 10, 1)));
                return ApiResponse.success(new FavoriteEventExportPage(10L, items, 2L, true));
            }
            List<EventItem> items = List.of(
                    new EventItem(3L, 1L, "PRODUCT", 12L, false, LocalDateTime.of(2026, 12, 29, 11, 0)));
            return ApiResponse.success(new FavoriteEventExportPage(10L, items, null, false));
        }

        @Override
        public ApiResponse<FavoriteSnapshotPage> favorites(String token, long afterFavoriteId, Long watermark, int limit) {
            favoriteCalls++;
            List<FavoriteItem> items = List.of(
                    new FavoriteItem(1L, 3L, "PRODUCT", 12L, true, LocalDateTime.of(2026, 10, 1, 8, 0), 0L),
                    new FavoriteItem(2L, 4L, "WINDOW", 5L, true, LocalDateTime.of(2026, 10, 1, 8, 0), 0L));
            return ApiResponse.success(new FavoriteSnapshotPage(5L, 10L, items, null, false));
        }
    }

    /**
     * 完整回填：固定水位线分页回放事件、跳过窗口收藏、补齐老收藏且完成后不再拉取。
     */
    @Test
    void backfillReplaysEventsAndSnapshotThenMarksCompleted() {
        FakeMetaMapper meta = new FakeMetaMapper();
        RecordingProjection projection = new RecordingProjection();
        FakeClient client = new FakeClient();
        FavoriteBackfillServiceImpl service = new FavoriteBackfillServiceImpl(
                meta, projection, client, new NoopTransactionManager(), "tok",
                true, 200, 100, 5000L, 300000L);

        assertTrue(service.runBackfillOnce());

        // 事件回放：两页，首屏不带水位线，后续页原样传回首屏固定的 10。
        assertEquals(List.of(0L, 2L), client.eventAfterIds);
        assertEquals(10L, client.eventWatermarks.get(1));
        // 窗口收藏不投影；仅两条菜品事件进入投影，取消墓碑同样保留。
        assertEquals(2, projection.events.size());
        assertEquals("favorite:1", projection.events.get(0).eventId());
        assertTrue(projection.events.get(0).active());
        assertEquals("favorite:3", projection.events.get(1).eventId());
        assertEquals(false, projection.events.get(1).active());
        // 进度推进到末条事件编号。
        assertEquals(3L, meta.lastEventId);
        // 快照只写入菜品老收藏，sourceVersion=0 且不伪造事件事实。
        assertEquals(List.of(3L), projection.snapshotUserIds);
        assertEquals(List.of(0L), projection.snapshotVersions);
        assertTrue(meta.snapshotCompleted);
        assertNotNull(meta.completedAt);

        // 完成后再次调用直接返回，不重复请求用户服务。
        int eventCalls = client.eventAfterIds.size();
        int snapshotCalls = client.favoriteCalls;
        assertTrue(service.runBackfillOnce());
        assertEquals(eventCalls, client.eventAfterIds.size());
        assertEquals(snapshotCalls, client.favoriteCalls);
    }

    /**
     * 用户服务导出失败时必须抛出异常触发退避重试，不能推进进度或标记完成。
     */
    @Test
    void failedExportThrowsAndKeepsProgress() {
        FakeMetaMapper meta = new FakeMetaMapper();
        RecordingProjection projection = new RecordingProjection();
        FavoriteStatisticsSourceClient failing = new FavoriteStatisticsSourceClient() {
            @Override
            public ApiResponse<FavoriteEventExportPage> events(String token, long afterId, Long watermark, int limit) {
                return new ApiResponse<>("COMMON_500", "服务不可用", null);
            }

            @Override
            public ApiResponse<FavoriteSnapshotPage> favorites(String token, long afterFavoriteId, Long watermark, int limit) {
                return new ApiResponse<>("COMMON_500", "服务不可用", null);
            }
        };
        FavoriteBackfillServiceImpl service = new FavoriteBackfillServiceImpl(
                meta, projection, failing, new NoopTransactionManager(), "tok",
                true, 200, 100, 5000L, 300000L);

        assertThrows(IllegalStateException.class, service::runBackfillOnce);
        assertEquals(0L, meta.lastEventId);
        assertTrue(!meta.snapshotCompleted);
        assertEquals(null, meta.completedAt);
        assertTrue(projection.events.isEmpty());
    }
}
