package com.hbue.ordering.notification.task;

import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.notification.service.ChatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * AI 助手展示会话留存清理任务。
 *
 * <p>保留期与 AI 服务会话 TTL 保持一致（默认 7 天）：清理最近消息时间早于截止时间的
 * AI 助手会话及其消息、已读水位与待投递事件，订单聊天会话不受影响。多实例通过
 * {@link ScheduledTaskLock} 取得全局租约，只有抢到租约的实例执行；单轮最多清理若干批，
 * 避免一次持有过多行锁。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
@ConditionalOnProperty(name = "notification.chat.enabled", havingValue = "true")
public class AiChatRetentionTask {

    /** 日志对象，只记录清理数量与异常类型。 */
    private static final Logger log = LoggerFactory.getLogger(AiChatRetentionTask.class);

    /** 全局调度租约名称。 */
    private static final String LOCK_TASK = "notification-ai-chat-retention";

    /** 单轮最多清理批次数，防止单次调度长时间占用数据库。 */
    private static final int MAX_BATCHES = 10;

    /** 聊天业务接口。 */
    private final ChatService chats;

    /** 多实例调度租约。 */
    private final ScheduledTaskLock locks;

    /** AI 展示会话留存天数。 */
    private final int retentionDays;

    /** 单批清理上限。 */
    private final int batchSize;

    /**
     * 创建留存清理任务。
     *
     * @param chats         聊天业务接口
     * @param locks         多实例调度租约
     * @param retentionDays 留存天数
     * @param batchSize     单批清理上限
     */
    public AiChatRetentionTask(ChatService chats, ScheduledTaskLock locks,
                               @Value("${notification.chat.ai-retention-days:7}") int retentionDays,
                               @Value("${notification.chat.ai-retention-batch:200}") int batchSize) {
        this.chats = chats;
        this.locks = locks;
        this.retentionDays = Math.max(1, retentionDays);
        this.batchSize = Math.max(1, batchSize);
    }

    /**
     * 按配置 cron 清理超过留存期的 AI 展示会话，默认每天 03:15。
     */
    @Scheduled(cron = "${notification.chat.ai-retention-cron:0 15 3 * * *}")
    public void purgeExpiredAiHistory() {
        var lease = locks.tryAcquire(LOCK_TASK, Duration.ofSeconds(300));
        if (lease == null) {
            return;
        }
        try (lease) {
            LocalDateTime cutoff = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusDays(retentionDays);
            int total = 0;
            for (int batch = 0; batch < MAX_BATCHES; batch++) {
                int removed = chats.purgeExpiredAiHistory(cutoff, batchSize);
                total += removed;
                if (removed < batchSize) {
                    break;
                }
            }
            if (total > 0) {
                log.info("AI 展示会话留存清理完成，removedConversations={}，retentionDays={}", total, retentionDays);
            }
        } catch (RuntimeException exception) {
            // 单轮清理失败不能终止调度线程，下一轮会重新扫描。
            log.warn("AI 展示会话留存清理异常，本轮结束，exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
