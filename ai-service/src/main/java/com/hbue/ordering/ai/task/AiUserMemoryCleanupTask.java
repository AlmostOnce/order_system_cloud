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
 * 长期偏好记忆定时维护任务：账号注销删除重试。
 *
 * <p>任务通过 Redis {@link ScheduledTaskLock} 抢全局租约，多实例部署时同一时刻只有
 * 一个实例执行。偏好统一永久保存，不再有过期清理；本任务专门收敛账号注销时因 Milvus
 * 或数据库短暂故障留下的 {@code DELETING} 行，失败会记录 ERROR 级别告警日志。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Component
public class AiUserMemoryCleanupTask {

    /** 日志只记录数量与异常类型，不记录记忆正文。 */
    private static final Logger log = LoggerFactory.getLogger(AiUserMemoryCleanupTask.class);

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
