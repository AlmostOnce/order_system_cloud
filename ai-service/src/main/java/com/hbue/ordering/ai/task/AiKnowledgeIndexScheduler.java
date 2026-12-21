package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.service.AiKnowledgeSyncService;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 知识库索引对账任务。
 *
 * <p>多实例部署时每个实例都会触发 {@code @Scheduled}，因此先用
 * {@link ScheduledTaskLock} 取得全局租约 {@code ai-knowledge-sync}，只有抢到租约的
 * 实例执行本轮扫描；其余实例直接跳过，由下一轮调度自然接手。租约不自动续期，
 * 单轮处理数量由同步服务限制，保证租约到期前能释放。</p>
 *
 * <p>任务只负责调度与租约，扫描条件、原件拉取与失败记录都在
 * {@link AiKnowledgeSyncService} 中实现：待处理、失败未超限以及模型/结构过期的文档
 * 都会被重新索引，成功状态与失败摘要写回台账。知识库功能关闭时整轮跳过，不访问
 * 文件服务与向量库。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Component
public class AiKnowledgeIndexScheduler {

    /**
     * 日志只记录轮次统计，不写入文档正文或内网地址。
     */
    private static final Logger log = LoggerFactory.getLogger(AiKnowledgeIndexScheduler.class);

    /**
     * 全局调度租约名称，与单文档租约（前缀相同、后缀为文档编号）区分。
     */
    private static final String LOCK_TASK = "ai-knowledge-sync";

    private final AiKnowledgeProperties properties;
    private final AiKnowledgeSyncService syncService;
    private final ScheduledTaskLock locks;

    /**
     * 创建知识索引对账任务。
     *
     * @param properties 知识库配置
     * @param syncService 索引编排服务
     * @param locks 多实例调度租约
     */
    public AiKnowledgeIndexScheduler(AiKnowledgeProperties properties,
                                     AiKnowledgeSyncService syncService,
                                     ScheduledTaskLock locks) {
        this.properties = properties;
        this.syncService = syncService;
        this.locks = locks;
    }

    /**
     * 按配置间隔扫描并重建需要更新的知识文档。
     *
     * <p>扫描间隔来自 {@code ai.knowledge.sync.scan-interval-ms}，默认 5 分钟。租约
     * 获取失败（另一实例执行中或 Redis 不可用）时本轮直接跳过，不降级成多实例并行。</p>
     */
    @Scheduled(fixedDelayString = "${ai.knowledge.sync.scan-interval-ms:300000}")
    public void reconcile() {
        if (!properties.isEnabled()) {
            return;
        }
        var lease = locks.tryAcquire(LOCK_TASK, Duration.ofSeconds(properties.getSync().getLockLeaseSeconds()));
        if (lease == null) {
            return;
        }
        try (lease) {
            var result = syncService.syncPending();
            if (result.attempted() > 0) {
                log.info("知识库索引对账完成，attempted={}，succeeded={}，failed={}，chunks={}",
                        result.attempted(), result.succeeded(), result.failed(), result.chunks());
            }
        } catch (RuntimeException exception) {
            // 单轮扫描异常不能终止调度线程，下一轮会重新统计待处理文档。
            log.warn("知识库索引对账异常，本轮结束，exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
