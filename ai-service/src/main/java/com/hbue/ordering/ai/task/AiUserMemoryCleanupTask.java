package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 长期偏好记忆定时维护任务：过期物理清理与账号注销删除重试。
 *
 * <p>两个任务都通过 Redis {@link ScheduledTaskLock} 抢全局租约，多实例部署时同一时刻只有
 * 一个实例执行。过期清理按固定 TTL 物理删除向量与台账，不因功能开关关闭而停止，
 * 保证历史遗留数据到期仍被清理；删除重试任务专门收敛账号注销时因 Milvus 或数据库短暂
 * 故障留下的 {@code DELETING} 行，失败会记录 ERROR 级别告警日志。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Component
public class AiUserMemoryCleanupTask {

    /** 日志只记录数量与异常类型，不记录记忆正文。 */
    private static final Logger log = LoggerFactory.getLogger(AiUserMemoryCleanupTask.class);

    /** 过期清理全局锁键名。 */
    private static final String LOCK_EXPIRED = "ai-user-memory-cleanup";

    /** 注销删除重试全局锁键名。 */
    private static final String LOCK_RETRY = "ai-user-memory-deletion-retry";

    /** 长期记忆服务。 */
    private final AiUserMemoryService memoryService;

    /** 业务配置，提供租约时长。 */
    private final AiProperties properties;

    /** Redis 调度锁。 */
    private final ScheduledTaskLock locks;

    /**
     * 创建长期记忆维护任务。
     *
     * @param memoryService 长期记忆服务
     * @param properties    业务配置
     * @param locks         Redis 调度锁
     */
    public AiUserMemoryCleanupTask(AiUserMemoryService memoryService,
                                   AiProperties properties,
                                   ScheduledTaskLock locks) {
        this.memoryService = memoryService;
        this.properties = properties;
        this.locks = locks;
    }

    /**
     * 按配置 cron 物理清理已过期长期记忆（先删向量再删台账）。
     *
     * <p>服务内部已捕获异常并记录日志，本方法不向调度线程抛出异常。</p>
     */
    @Scheduled(cron = "${ai.memory.long-term.cleanup-cron:0 50 3 * * *}")
    public void cleanupExpired() {
        long leaseSeconds = properties.getMemory().getLongTerm().getLockLeaseSeconds();
        var lease = locks.tryAcquire(LOCK_EXPIRED, Duration.ofSeconds(Math.max(leaseSeconds, 30)));
        if (lease == null) {
            return;
        }
        try (lease) {
            int removed = memoryService.cleanupExpired();
            if (removed > 0) {
                log.info("过期长期记忆清理完成，删除行数={}", removed);
            }
        } catch (RuntimeException exception) {
            log.warn("执行过期长期记忆清理任务失败，exceptionType={}", exception.getClass().getSimpleName());
        }
    }

    /**
     * 定时重试账号注销遗留的 DELETING 记忆清理。
     *
     * <p>失败用户由服务内部记录 ERROR 告警并保留 DELETING 状态，下一轮继续重试。</p>
     */
    @Scheduled(fixedDelayString = "${ai.memory.long-term.deletion-retry-interval-ms:60000}",
            initialDelayString = "${ai.memory.long-term.deletion-retry-initial-delay-ms:30000}")
    public void retryDeleting() {
        long leaseSeconds = properties.getMemory().getLongTerm().getLockLeaseSeconds();
        var lease = locks.tryAcquire(LOCK_RETRY, Duration.ofSeconds(Math.max(leaseSeconds, 30)));
        if (lease == null) {
            return;
        }
        try (lease) {
            int completed = memoryService.retryDeleting();
            if (completed > 0) {
                log.info("账号注销长期记忆删除重试完成，用户数={}", completed);
            }
        } catch (RuntimeException exception) {
            log.warn("执行长期记忆删除重试任务失败，exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
