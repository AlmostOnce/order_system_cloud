package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiVectorSyncResponse;
import com.hbue.ordering.ai.service.AiVectorMenuService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 菜单向量入库的启动补偿与定时对账任务。
 *
 * <p>启动后先尝试执行一次差量同步，让新环境或重启后的向量索引自动对齐商品快照；
 * 失败（例如 product-service 尚未就绪、Ollama 模型缺失或 Milvus 短暂不可达）不阻断
 * 服务启动，按 {@code ai.vector.menu.bootstrap-retry-delay-ms} 周期重试直到成功一次。
 * 之后每天按 {@code ai.vector.menu.reconcile-cron} 做定时对账，补偿同步期间漏掉的
 * 菜品变更。</p>
 *
 * <p>多实例部署时每个实例都会触发调度，但同步入口使用 Redis 分布式租约
 * {@code ScheduledTaskLock}：未抢到租约的实例安静跳过，由持锁实例执行；Redis 不可用时
 * 所有实例都跳过本轮，宁可少跑一次也不无锁并行写同一批 Milvus 主键。</p>
 *
 * <p>当 {@code AI_VECTORSTORE_TYPE=none} 时 VectorStore 未装配，任务直接跳过，不影响
 * 单轮对话与存活探测；任务异常只记录服务端日志，不向上抛出影响其它调度。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Component
public class AiVectorMenuSyncTask {

    /**
     * 日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AiVectorMenuSyncTask.class);

    /**
     * 菜单向量同步服务。
     */
    private final AiVectorMenuService aiVectorMenuService;

    /**
     * 是否启用启动后自动同步；关闭后仍保留定时对账。
     */
    private final boolean bootstrapEnabled;

    /**
     * 应用是否已就绪；在 ApplicationReadyEvent 之前不访问 Nacos/Feign 与 Milvus。
     */
    private volatile boolean applicationReady;

    /**
     * 启动同步是否已成功一次；成功后固定延迟调度不再重复执行启动补偿。
     */
    private volatile boolean bootstrapSynchronized;

    /**
     * 创建菜单向量同步任务。
     *
     * @param aiVectorMenuService 菜单向量服务
     * @param aiProperties        AI 业务参数配置
     */
    public AiVectorMenuSyncTask(AiVectorMenuService aiVectorMenuService, AiProperties aiProperties) {
        this.aiVectorMenuService = aiVectorMenuService;
        this.bootstrapEnabled = aiProperties.getVector().getMenu().isBootstrapEnabled();
    }

    /**
     * 标记应用就绪，避免在 Nacos 服务发现与 Feign 客户端初始化完成前发起远程调用。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void markApplicationReady() {
        applicationReady = true;
    }

    /**
     * 启动补偿同步：成功一次后不再执行；失败等待下个固定延迟周期重试。
     *
     * <p>固定延迟而非固定频率是为了让上一次同步结束后再等待重试间隔，避免慢同步
     * 叠加多个执行线程；启动延迟由配置控制，给服务注册与依赖就绪留出时间。</p>
     */
    @Scheduled(initialDelayString = "${ai.vector.menu.bootstrap-initial-delay-ms:10000}",
            fixedDelayString = "${ai.vector.menu.bootstrap-retry-delay-ms:60000}")
    public void bootstrapSynchronize() {
        if (!bootstrapEnabled || !applicationReady || bootstrapSynchronized) {
            return;
        }
        if (!aiVectorMenuService.isVectorStoreAvailable()) {
            // 向量库通路未启用时无需重试；单轮对话仍可正常工作。
            return;
        }
        try {
            Optional<AiVectorSyncResponse> result = aiVectorMenuService.syncMenuVectorsIfIdle(false);
            if (result.isEmpty()) {
                // 租约被其它实例持有或 Redis 不可用，本轮跳过，由下一轮自然重试。
                log.debug("启动菜单向量同步跳过：未获取到同步租约");
                return;
            }
            bootstrapSynchronized = true;
            AiVectorSyncResponse response = result.get();
            log.info("启动菜单向量同步完成：total={}, indexed={}, skipped={}, removed={}, durationMs={}",
                    response.totalDocuments(), response.indexedDocuments(), response.skippedDocuments(),
                    response.removedDocuments(), response.durationMs());
        } catch (RuntimeException exception) {
            // 启动同步失败不能拖垮服务；记录告警，下个固定延迟周期继续尝试。
            log.warn("启动菜单向量同步失败，将在下个周期重试", exception);
        }
    }

    /**
     * 定时全量差量对账，补偿商品上下架与内容变更。
     *
     * <p>与启动补偿不同，该方法每次触发都会尝试获取同步租约，成功后继续按 cron 周期
     * 执行，不设置“只执行一次”标记。</p>
     */
    @Scheduled(cron = "${ai.vector.menu.reconcile-cron:0 10 4 * * *}")
    public void reconcile() {
        if (!aiVectorMenuService.isVectorStoreAvailable()) {
            return;
        }
        try {
            Optional<AiVectorSyncResponse> result = aiVectorMenuService.syncMenuVectorsIfIdle(false);
            if (result.isEmpty()) {
                log.debug("菜单向量定时对账跳过：未获取到同步租约");
                return;
            }
            AiVectorSyncResponse response = result.get();
            log.info("菜单向量定时对账完成：total={}, indexed={}, skipped={}, removed={}, durationMs={}",
                    response.totalDocuments(), response.indexedDocuments(), response.skippedDocuments(),
                    response.removedDocuments(), response.durationMs());
        } catch (RuntimeException exception) {
            log.warn("菜单向量定时对账失败，等待下个周期重试", exception);
        }
    }
}
