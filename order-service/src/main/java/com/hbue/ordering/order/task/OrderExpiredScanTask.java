package com.hbue.ordering.order.task;

import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.service.OrderTimeoutService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 超时未支付订单的数据库兜底扫描。
 *
 * <p>存在的理由：Outbox 只保证「超时事件不会丢」，不能保证「事件一定被消费成功」。
 * 消费端反复失败进入死信后，原设计只记录一条「需人工补偿」日志，订单会永久停留在待支付，
 * 库存不回补、优惠券不释放、账号注销被阻断。本任务提供一条不依赖消息中间件的收敛路径。</p>
 *
 * <p>与 MQ 链路的关系是「并存且可重复触发」，不是替代：两者都调用
 * {@link OrderTimeoutService#expire(Long)}，判定条件（状态 + 截止时间）与关单逻辑完全相同，
 * 因此同一订单被两条链路同时命中时，后到的一方看到状态已不是待支付便直接返回，
 * 库存与优惠券只回补一次。</p>
 *
 * <p>分批与容错：单批按 {@code expires_at} 升序取有限条，积压时不会一次拉全表；
 * 单笔失败只记录告警并继续处理同批其他订单，不能因为一笔库存服务异常把整批卡住。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Component
@ConditionalOnProperty(name = "order.payment-timeout.scan-enabled", havingValue = "true", matchIfMissing = true)
public class OrderExpiredScanTask {

    /**
     * 日志对象：只记录订单号与错误类型，不打印订单内容。
     */
    private static final Logger LOG = LoggerFactory.getLogger(OrderExpiredScanTask.class);

    /**
     * 超时订单查询。
     */
    private final OrderMapper orders;

    /**
     * 超时关单入口，与 MQ 消费端共用同一实现。
     */
    private final OrderTimeoutService timeouts;

    /**
     * 单批最大处理条数。
     */
    private final int batchSize;

    /**
     * 创建兜底扫描任务。
     *
     * @param orders    超时订单查询
     * @param timeouts  超时关单入口
     * @param batchSize 单批最大处理条数
     */
    public OrderExpiredScanTask(OrderMapper orders, OrderTimeoutService timeouts,
                                @Value("${order.payment-timeout.scan-batch-size:200}") int batchSize) {
        this.orders = orders;
        this.timeouts = timeouts;
        // 批量上限必须有界：配置成 0 或负数会让 LIMIT 失去意义，这里收敛到至少 1 条。
        this.batchSize = Math.max(1, batchSize);
    }

    /**
     * 周期性扫描已过支付截止时间仍待支付的订单并关单。
     *
     * <p>使用 {@code fixedDelay} 而不是 {@code fixedRate}：一批订单处理耗时超过间隔时，
     * 下一轮应该在一轮结束之后再开始，避免任务重叠把同一批订单重复拉进内存。</p>
     */
    @Scheduled(fixedDelayString = "${order.payment-timeout.scan-delay-ms:60000}",
            initialDelayString = "${order.payment-timeout.scan-initial-delay-ms:60000}")
    public void scan() {
        List<Long> expired;
        try {
            expired = orders.selectExpiredPendingIds(batchSize);
        } catch (RuntimeException exception) {
            // 查询失败（数据库不可用等）不能抛出，否则调度线程会停止后续所有轮次。
            LOG.warn("超时订单兜底扫描查询失败，错误类型={}", exception.getClass().getSimpleName());
            return;
        }
        if (expired == null || expired.isEmpty()) return;
        int failed = 0;
        for (Long orderId : expired) {
            try {
                timeouts.expire(orderId);
            } catch (RuntimeException exception) {
                // 单笔失败不影响同批其他订单；下一轮扫描会再次命中它，直到关单成功。
                failed++;
                LOG.warn("超时订单兜底关单未完成，orderId={}，错误类型={}",
                        orderId, exception.getClass().getSimpleName());
            }
        }
        if (failed > 0) {
            LOG.warn("超时订单兜底扫描本轮完成，命中={}，未完成={}", expired.size(), failed);
        }
    }
}
