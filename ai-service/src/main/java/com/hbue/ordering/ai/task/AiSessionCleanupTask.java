package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.session.SessionService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * AI 会话与投递账本留存清理任务。
 *
 * <p>保留期由 {@code ai.memory.session-ttl-days}（默认 7 天）控制：调用 Spring AI 会话服务
 * 删除已过期的会话（事件与归属索引随外键级联删除），同时删除创建时间早于留存截止时间的
 * 展示消息投递记录，避免对话正文在投递账本中长期残留。多实例通过
 * {@link ScheduledTaskLock} 取得全局租约，只有抢到租约的实例执行。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
public class AiSessionCleanupTask {

    /** 日志对象，只记录清理数量与异常类型，不记录对话正文。 */
    private static final Logger log = LoggerFactory.getLogger(AiSessionCleanupTask.class);

    /** 全局调度租约名称。 */
    private static final String LOCK_TASK = "ai-session-cleanup";

    /** 会话服务，按过期时间删除会话与事件。 */
    private final SessionService sessionService;

    /** 展示消息投递账本数据访问。 */
    private final AiMessageOutboxMapper outboxMapper;

    /** 业务参数配置，提供留存天数。 */
    private final AiProperties properties;

    /** 多实例调度租约。 */
    private final ScheduledTaskLock locks;

    /**
     * 创建会话清理任务。
     *
     * @param sessionService 会话服务
     * @param outboxMapper   投递账本数据访问
     * @param properties     业务参数配置
     * @param locks          多实例调度租约
     */
    public AiSessionCleanupTask(SessionService sessionService, AiMessageOutboxMapper outboxMapper,
                                AiProperties properties, ScheduledTaskLock locks) {
        this.sessionService = sessionService;
        this.outboxMapper = outboxMapper;
        this.properties = properties;
        this.locks = locks;
    }

    /**
     * 按配置 cron 清理过期会话与投递账本，默认每天 03:30。
     */
    @Scheduled(cron = "${ai.memory.cleanup-cron:0 30 3 * * *}")
    public void cleanup() {
        var lease = locks.tryAcquire(LOCK_TASK, Duration.ofSeconds(300));
        if (lease == null) {
            return;
        }
        try (lease) {
            int sessions = sessionService.deleteExpiredSessions(Instant.now());
            int ttlDays = Math.max(1, properties.getMemory().getSessionTtlDays());
            LocalDateTime cutoff = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusDays(ttlDays);
            int outbox = outboxMapper.deleteCreatedBefore(cutoff);
            if (sessions > 0 || outbox > 0) {
                log.info("AI 会话留存清理完成，expiredSessions={}，expiredOutbox={}，retentionDays={}",
                        sessions, outbox, ttlDays);
            }
        } catch (RuntimeException exception) {
            // 单轮清理失败不能终止调度线程，下一轮会重新扫描。
            log.warn("AI 会话留存清理异常，本轮结束，exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
