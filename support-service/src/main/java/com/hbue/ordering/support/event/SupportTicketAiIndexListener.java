package com.hbue.ordering.support.event;

import com.hbue.ordering.support.config.SupportTicketAiProperties;
import com.hbue.ordering.support.service.SupportTicketAiService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 工单向量索引异步监听器。
 *
 * <p>使用 {@link TransactionalEventListener} 的 AFTER_COMMIT 阶段：只有工单事务真正提交后
 * 才触发索引，回滚工单不会产生孤儿向量；监听器不在提交线程上执行 HTTP 与 embedding，
 * 而是投递到有界守护线程池，学生提交工单或补充说明不会被向量同步延迟拖慢。</p>
 *
 * <p>队列满时丢弃新任务并记录告警日志（不抛给已提交的工单业务）。丢失的自动索引可由
 * 下次补充说明或管理端「补索引」接口按内容哈希幂等补齐。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
public class SupportTicketAiIndexListener {

    /** 日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(SupportTicketAiIndexListener.class);

    /** 索引任务队列容量上限，防止 ai-service 长时间不可用时任务在内存无限堆积。 */
    private static final int QUEUE_CAPACITY = 200;

    private final SupportTicketAiService ticketAiService;
    private final SupportTicketAiProperties properties;

    /** 单线程串行消费（最多 2 线程）的小容量队列执行器。 */
    private final ExecutorService executor;

    /**
     * 创建索引监听器。
     */
    public SupportTicketAiIndexListener(SupportTicketAiService ticketAiService,
                                        SupportTicketAiProperties properties) {
        this.ticketAiService = ticketAiService;
        this.properties = properties;
        this.executor = new ThreadPoolExecutor(1, 2, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "support-ticket-ai-index");
                    thread.setDaemon(true);
                    return thread;
                },
                (r, pool) -> log.warn("工单自动索引队列已满，本次索引任务丢弃，可由后续变更或手动补索引补偿"));
    }

    /**
     * 工单事务提交后接收索引事件。
     *
     * @param event 索引事件
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = false)
    public void onTicketChanged(SupportTicketIndexEvent event) {
        if (!properties.isEnabled() || !properties.isAutoIndexOnChange()
                || event == null || event.ticketId() == null) {
            return;
        }
        String ticketId = event.ticketId();
        executor.execute(() -> ticketAiService.syncTicketIndexQuietly(ticketId));
    }

    /** 应用关闭时优雅停止接收新任务。 */
    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
