package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.RefundProjectionMapper;
import com.hbue.ordering.statistics.messaging.RefundedEvent;
import com.hbue.ordering.statistics.model.RefundEventDO;
import com.hbue.ordering.statistics.service.RefundProjectionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 退款事件投影的实现：退款事实表唯一的写入口。
 *
 * <p>幂等策略：{@code refund_id} 主键与 {@code event_id} 唯一键共同保证同一退款单只落一条；
 * 重复消息逐字段比对（金额按数值比较忽略标度差异），一致时幂等吸收，不一致时抛出异常
 * 交由 RocketMQ 重试与死信排查，避免把不同业务载荷误当成正常重放。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Service
public class RefundProjectionServiceImpl implements RefundProjectionService {

    /**
     * 退款事实表数据访问对象。
     */
    private final RefundProjectionMapper mapper;

    /**
     * 管理端报表短时缓存，用于在退款事实提交后使报表缓存失效。
     */
    private final AdminReportCacheService reportCache;

    /**
     * 注入退款事实 Mapper 与报表缓存。
     *
     * @param mapper      退款事实表数据访问对象
     * @param reportCache 管理端报表短时缓存
     */
    public RefundProjectionServiceImpl(RefundProjectionMapper mapper, AdminReportCacheService reportCache) {
        this.mapper = mapper;
        this.reportCache = reportCache;
    }

    /**
     * 幂等保存退款完成事件。
     *
     * <p>事务覆盖「判重插入 + 冲突读取比对」两步：插入失败（已存在）时读取既有行比对，
     * 不一致抛异常使本次消费回滚并交由 Broker 重投，不在库中留下半截数据。</p>
     *
     * @param event 退款完成事件
     */
    @Override
    @Transactional
    public void record(RefundedEvent event) {
        if (event == null || !event.valid()) {
            throw new IllegalArgumentException("退款事件格式不正确");
        }
        RefundEventDO row = new RefundEventDO();
        row.setRefundId(event.refundId());
        row.setEventId(event.eventId());
        row.setOrderId(event.orderId());
        row.setWindowId(event.windowId());
        row.setProductId(event.productId());
        row.setProductName(event.productName());
        row.setQuantity(event.quantity());
        row.setAmount(event.amount());
        row.setRefundedAt(event.refundedAt());
        row.setEventVersion(event.version());
        if (mapper.insertIfAbsent(row) == 1) {
            // 只有首次落库改变了退款事实；在事务提交后让报表缓存失效，重复消息无需再次失效。
            reportCache.invalidateAfterCommit();
            return;
        }
        // 唯一键冲突本身不能证明消息是安全重放；逐字段比对后才允许确认。
        RefundEventDO stored = mapper.selectByRefundId(event.refundId());
        if (stored == null) {
            throw new IllegalStateException("退款事件已存在但无法读取，拒绝确认消息");
        }
        boolean same = event.eventId().equals(stored.getEventId())
                && event.orderId().equals(stored.getOrderId())
                && event.windowId().equals(stored.getWindowId())
                && event.productId().equals(stored.getProductId())
                && event.productName().equals(stored.getProductName())
                && event.quantity().equals(stored.getQuantity())
                // 金额按数值比较，避免 DECIMAL 返回标度与消息中 0.00/0 差异被误判为冲突。
                && stored.getAmount() != null && stored.getAmount().compareTo(event.amount()) == 0
                && event.refundedAt().equals(stored.getRefundedAt())
                && stored.getEventVersion() != null && stored.getEventVersion() == event.version();
        if (!same) {
            throw new IllegalStateException("同一退款单对应了不同退款事实");
        }
    }
}
