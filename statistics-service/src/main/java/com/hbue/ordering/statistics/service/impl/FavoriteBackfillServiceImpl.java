package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.FavoriteEventExportPage;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.FavoriteEventExportPage.EventItem;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.FavoriteSnapshotPage;
import com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.FavoriteSnapshotPage.FavoriteItem;
import com.hbue.ordering.statistics.mapper.FavoriteBackfillMapper;
import com.hbue.ordering.statistics.messaging.FavoriteStatisticsMessage;
import com.hbue.ordering.statistics.model.FavoriteBackfillMetaDO;
import com.hbue.ordering.statistics.service.FavoriteBackfillService;
import com.hbue.ordering.statistics.service.FavoriteProjectionService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 收藏榜历史回填实现：启动就绪后后台异步执行，支持断点续跑与指数退避重试。
 *
 * <p>回填分三阶段：
 * <ol>
 *   <li>阶段一（发件箱事件回放）：按 {@code afterId} 游标分页拉取历史收藏事件，每页在同一本地事务内
 *       逐条调用与实时消费相同的投影方法并推进 {@code last_event_id}；首屏固定 watermark 防止范围漂移；</li>
 *   <li>阶段二（当前有效收藏快照）：拉取当前仍存在的收藏关系，{@code sourceVersion=0} 的老收藏只写状态表
 *       贡献总榜，不伪造事件进入月/周新增；{@code sourceVersion>0} 的关系由版本保护自然去重；</li>
 *   <li>阶段三（完成标记）：写入 {@code backfill_completed_at}，之后仅依赖实时 MQ 增量更新。</li>
 * </ol>
 * 实时消费与回填共用同一套幂等写入 SQL，可并发重入、无需停服或暂停用户收藏。</p>
 */
@Service
public class FavoriteBackfillServiceImpl implements FavoriteBackfillService {

    /**
     * 日志只记录阶段、编号与异常类型，不输出用户编号或哈希。
     */
    private static final Logger log = LoggerFactory.getLogger(FavoriteBackfillServiceImpl.class);

    /**
     * 收藏榜回填进度元数据访问层。
     */
    private final FavoriteBackfillMapper metaMapper;

    /**
     * 收藏事件投影服务，与实时消费共用同一写入逻辑。
     */
    private final FavoriteProjectionService projection;

    /**
     * 用户服务内部只读导出客户端。
     */
    private final FavoriteStatisticsSourceClient source;

    /**
     * 页级事务模板：每页投影写入与进度推进在同一本地事务内提交。
     */
    private final TransactionTemplate transactionTemplate;

    /**
     * 服务间内部共享令牌。
     */
    private final String internalToken;

    /**
     * 发件箱导出每页条数，范围 1 至 500。
     */
    private final int eventPageSize;

    /**
     * 当前有效收藏快照每页条数，用户服务上限 100。
     */
    private final int snapshotPageSize;

    /**
     * 是否启用启动后台回填。
     */
    private final boolean enabled;

    /**
     * 失败重试基础退避毫秒数。
     */
    private final long retryBaseMs;

    /**
     * 失败重试最大退避毫秒数。
     */
    private final long retryMaxMs;

    /**
     * 单线程后台执行器，守护线程不阻塞进程退出。
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "favorite-ranking-backfill");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 停止标记，容器关闭时中断后台循环。
     */
    private volatile boolean stopped = false;

    /**
     * 注入回填依赖与配置；页大小越界时在启动阶段直接拒绝，避免以非法参数反复请求用户服务。
     *
     * @param metaMapper          回填元数据 Mapper
     * @param projection          收藏投影服务
     * @param source              用户服务内部导出客户端
     * @param transactionManager  事务管理器，用于构建页级事务模板
     * @param internalToken       服务间内部令牌
     * @param enabled             是否启用后台回填
     * @param eventPageSize       发件箱导出页大小
     * @param snapshotPageSize    收藏快照页大小
     * @param retryBaseMs         失败重试基础退避毫秒数
     * @param retryMaxMs          失败重试最大退避毫秒数
     */
    public FavoriteBackfillServiceImpl(FavoriteBackfillMapper metaMapper,
                                       FavoriteProjectionService projection,
                                       FavoriteStatisticsSourceClient source,
                                       PlatformTransactionManager transactionManager,
                                       @Value("${internal.scope.token}") String internalToken,
                                       @Value("${statistics.favorite.backfill.enabled:true}") boolean enabled,
                                       @Value("${statistics.favorite.backfill.page-size:200}") int eventPageSize,
                                       @Value("${statistics.favorite.backfill.snapshot-page-size:100}") int snapshotPageSize,
                                       @Value("${statistics.favorite.backfill.retry-base-ms:5000}") long retryBaseMs,
                                       @Value("${statistics.favorite.backfill.retry-max-ms:300000}") long retryMaxMs) {
        if (eventPageSize < 1 || eventPageSize > 500) {
            throw new IllegalStateException("收藏榜回填事件页大小必须在 1 到 500 之间");
        }
        if (snapshotPageSize < 1 || snapshotPageSize > 100) {
            throw new IllegalStateException("收藏榜回填快照页大小必须在 1 到 100 之间");
        }
        this.metaMapper = metaMapper;
        this.projection = projection;
        this.source = source;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.internalToken = internalToken;
        this.enabled = enabled;
        this.eventPageSize = eventPageSize;
        this.snapshotPageSize = snapshotPageSize;
        this.retryBaseMs = Math.max(1000L, retryBaseMs);
        this.retryMaxMs = Math.max(this.retryBaseMs, retryMaxMs);
    }

    /**
     * 服务就绪后启动后台回填线程；不阻塞主启动流程与健康检查。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void startOnReady() {
        if (!enabled) {
            log.info("收藏榜历史回填已禁用，跳过启动回填");
            return;
        }
        worker.submit(this::runLoop);
    }

    /**
     * 容器关闭时中断后台回填；已提交的页进度保留在元数据表，下次启动可续跑。
     */
    @PreDestroy
    public void shutdown() {
        stopped = true;
        worker.shutdownNow();
    }

    /**
     * 后台重试循环：成功后退出；失败按指数退避重试，直到完成或服务停止。
     */
    private void runLoop() {
        int failures = 0;
        while (!stopped) {
            try {
                boolean done = runBackfillOnce();
                if (done) {
                    log.info("收藏榜历史回填已完成");
                }
                // 未完成且未抛异常只可能是服务正在停止，后台循环直接退出。
                return;
            } catch (Exception exception) {
                failures++;
                long delay = Math.min(retryMaxMs, retryBaseMs * (1L << Math.min(failures - 1, 10)));
                // 只输出异常类型与重试间隔，不输出用户编号等敏感数据。
                log.warn("收藏榜历史回填失败，{}ms 后重试 attempt={} type={}",
                        delay, failures, exception.getClass().getSimpleName());
                if (!sleepQuietly(delay)) {
                    return;
                }
            }
        }
    }

    /**
     * 执行一轮完整回填直到完成；已完成时直接返回。
     *
     * @return true 表示全量回填已完成
     */
    @Override
    public boolean runBackfillOnce() {
        metaMapper.insertMetaIfAbsent();
        FavoriteBackfillMetaDO meta = metaMapper.selectMeta();
        if (meta == null) {
            throw new IllegalStateException("收藏榜回填元数据读取失败");
        }
        if (meta.getBackfillCompletedAt() != null) {
            return true;
        }
        // 阶段一：回放发件箱历史事件；服务停止导致未跑完时不得推进完成标记。
        if (!replayOutboxEvents(meta)) {
            return false;
        }
        // 阶段二：补齐当前有效收藏快照（老收藏只写状态表）。
        FavoriteBackfillMetaDO refreshed = metaMapper.selectMeta();
        if (refreshed == null || !Boolean.TRUE.equals(refreshed.getSnapshotCompleted())) {
            if (!replayFavoriteSnapshot()) {
                return false;
            }
            metaMapper.markSnapshotCompleted();
        }
        // 阶段三：写入完成标记，之后仅依赖实时 MQ 增量。
        metaMapper.markBackfillCompleted();
        return true;
    }

    /**
     * 阶段一：按发件箱编号游标分页回放历史事件。
     *
     * <p>首屏不带 watermark 由用户服务固定上界，后续页原样传回；每页在独立事务内投影并推进
     * {@code last_event_id}，中断后从已提交页之后继续，不重复计数。</p>
     *
     * @param meta 回填元数据，{@code lastEventId} 作为起始游标
     * @return true 表示阶段一全部页已回放完成；false 表示服务停止中途退出
     */
    private boolean replayOutboxEvents(FavoriteBackfillMetaDO meta) {
        long afterId = meta.getLastEventId() == null ? 0L : meta.getLastEventId();
        Long watermark = null;
        while (!stopped) {
            FavoriteEventExportPage page = fetchEvents(afterId, watermark);
            if (watermark == null) {
                watermark = page.watermark();
            }
            List<EventItem> items = page.items();
            if (items == null) {
                throw new IllegalStateException("收藏事件导出响应缺少明细");
            }
            if (items.isEmpty() && Boolean.TRUE.equals(page.hasMore())) {
                throw new IllegalStateException("收藏事件导出返回空页但标记还有下一页");
            }
            final long pageAfterId = afterId;
            // 每页独立事务：事件投影与进度推进原子提交，失败整页回滚等待重试。
            transactionTemplate.executeWithoutResult(status -> {
                for (EventItem item : items) {
                    if (item == null || item.id() == null || item.id() <= 0) {
                        throw new IllegalArgumentException("收藏事件导出数据不完整");
                    }
                    if (!"PRODUCT".equals(item.targetType())) {
                        // 窗口收藏不进入菜品收藏榜，跳过。
                        continue;
                    }
                    FavoriteStatisticsMessage event = new FavoriteStatisticsMessage(
                            "favorite:" + item.id(), item.userId(), item.targetType(), item.targetId(),
                            item.active(), item.changedAt());
                    projection.applyEvent(event);
                }
                if (!items.isEmpty()) {
                    metaMapper.updateLastEventId(items.get(items.size() - 1).id());
                }
            });
            if (!items.isEmpty()) {
                afterId = items.get(items.size() - 1).id();
            }
            if (!Boolean.TRUE.equals(page.hasMore()) || page.nextCursor() == null) {
                return true;
            }
            // 游标必须严格前进，否则视为上游分页异常，抛错交退避重试而不是死循环。
            if (page.nextCursor() <= pageAfterId) {
                throw new IllegalStateException("收藏事件导出游标未前进");
            }
            afterId = page.nextCursor();
        }
        return false;
    }

    /**
     * 阶段二：分页读取当前有效收藏关系并写入状态表。
     *
     * <p>各页为独立快照，读取期间发生的取消由实时事件版本保护最终收敛，跨页缺失不解释为删除；
     * 中途失败重启时从头重放，版本条件 upsert 保证幂等。</p>
     *
     * @return true 表示快照全部页已处理完成；false 表示服务停止中途退出
     */
    private boolean replayFavoriteSnapshot() {
        long afterFavoriteId = 0L;
        Long watermark = null;
        while (!stopped) {
            FavoriteSnapshotPage page = fetchFavorites(afterFavoriteId, watermark);
            if (watermark == null) {
                watermark = page.watermark();
            }
            List<FavoriteItem> items = page.items();
            if (items == null) {
                throw new IllegalStateException("收藏快照导出响应缺少明细");
            }
            if (items.isEmpty() && Boolean.TRUE.equals(page.hasMore())) {
                throw new IllegalStateException("收藏快照导出返回空页但标记还有下一页");
            }
            final long pageAfterFavoriteId = afterFavoriteId;
            transactionTemplate.executeWithoutResult(status -> {
                for (FavoriteItem item : items) {
                    if (item == null || item.favoriteId() == null || item.favoriteId() <= 0) {
                        throw new IllegalArgumentException("收藏快照导出数据不完整");
                    }
                    if (!"PRODUCT".equals(item.targetType())) {
                        // 窗口收藏不进入菜品收藏榜，跳过。
                        continue;
                    }
                    long sourceVersion = item.sourceVersion() == null ? 0L : item.sourceVersion();
                    projection.applySnapshot(item.userId(), item.targetType(), item.targetId(),
                            sourceVersion, item.active(), item.createdAt());
                }
            });
            if (!items.isEmpty()) {
                afterFavoriteId = items.get(items.size() - 1).favoriteId();
            }
            if (!Boolean.TRUE.equals(page.hasMore()) || page.nextCursor() == null) {
                return true;
            }
            if (page.nextCursor() <= pageAfterFavoriteId) {
                throw new IllegalStateException("收藏快照导出游标未前进");
            }
            afterFavoriteId = page.nextCursor();
        }
        return false;
    }

    /**
     * 调用用户服务导出收藏事件页；响应非成功或缺少数据时抛错触发退避重试。
     *
     * @param afterId   上一页末条编号
     * @param watermark 首屏为 null，后续为固定上界
     * @return 事件分页
     */
    private FavoriteEventExportPage fetchEvents(long afterId, Long watermark) {
        ApiResponse<FavoriteEventExportPage> response =
                source.events(internalToken, afterId, watermark, eventPageSize);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            throw new IllegalStateException("无法从用户服务读取收藏事件导出页");
        }
        return response.getData();
    }

    /**
     * 调用用户服务导出当前有效收藏快照页；响应非成功或缺少数据时抛错触发退避重试。
     *
     * @param afterFavoriteId 上一页末条收藏编号
     * @param watermark       首屏为 null，后续为固定上界
     * @return 快照分页
     */
    private FavoriteSnapshotPage fetchFavorites(long afterFavoriteId, Long watermark) {
        ApiResponse<FavoriteSnapshotPage> response =
                source.favorites(internalToken, afterFavoriteId, watermark, snapshotPageSize);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            throw new IllegalStateException("无法从用户服务读取收藏快照导出页");
        }
        return response.getData();
    }

    /**
     * 可中断退避等待；被中断时恢复中断标记并返回 false 让后台循环退出。
     *
     * @param millis 等待毫秒数
     * @return true 正常等待结束，false 被中断
     */
    private boolean sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
