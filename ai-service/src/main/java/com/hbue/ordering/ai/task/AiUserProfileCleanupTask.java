package com.hbue.ordering.ai.task;

import com.hbue.ordering.ai.config.AiUserProfileProperties;
import com.hbue.ordering.ai.service.AiUserProfileService;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 过期用户画像定时清理任务。
 *
 * <p>画像到期后即使不被读取重算，也由本任务批量物理删除，落实「画像不长期留存、过期自动失效」。
 * 多实例部署通过 Redis {@link ScheduledTaskLock} 抢全局租约，保证只有一个实例执行删除。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
public class AiUserProfileCleanupTask {

    private static final Logger log = LoggerFactory.getLogger(AiUserProfileCleanupTask.class);

    /** 全局调度锁键名。 */
    private static final String LOCK_TASK = "ai-user-profile-cleanup";

    private final AiUserProfileService userProfileService;
    private final AiUserProfileProperties properties;
    private final ScheduledTaskLock locks;

    /**
     * 创建画像清理任务。
     *
     * @param userProfileService 画像服务
     * @param properties         画像配置
     * @param locks              Redis 调度锁
     */
    public AiUserProfileCleanupTask(AiUserProfileService userProfileService,
                                    AiUserProfileProperties properties,
                                    ScheduledTaskLock locks) {
        this.userProfileService = userProfileService;
        this.properties = properties;
        this.locks = locks;
    }

    /**
     * 按配置 cron 执行清理；功能关闭或未抢到锁时直接跳过。
     * 清理异常在服务内部已捕获并记日志，绝不抛出中断调度线程后续触发。
     */
    @Scheduled(cron = "${ai.profile.cleanup-cron:0 40 3 * * *}")
    public void cleanup() {
        if (!properties.isEnabled()) {
            return;
        }
        var lease = locks.tryAcquire(LOCK_TASK, Duration.ofMinutes(5));
        if (lease == null) {
            return;
        }
        try (lease) {
            int removed = userProfileService.cleanupExpired();
            if (removed > 0) {
                log.info("过期用户画像清理完成，删除行数={}", removed);
            }
        } catch (RuntimeException exception) {
            log.warn("执行过期画像清理任务失败，exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
