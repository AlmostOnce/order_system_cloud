package com.hbue.ordering.order.refund;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.order.mapper.RefundOutboxMapper;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderRefundDO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;

/**
 * 退款完成事件的本地 Outbox 写入器。
 *
 * <p>退款状态置为 SUCCESS 的本地事务已由退款服务开启；本类以 MANDATORY 加入同一事务，
 * 把退款快照序列化为事件并写入 {@code order_refund_outbox}。任一字段缺失或序列化失败时抛出
 * 异常，让退款状态、成功份数、订单快照与 outbox 一起回滚，不会出现退款已成功但统计永远
 * 收不到退款事实的窗口。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Service
public class RefundOutboxWriter {

    /**
     * 退款事件 outbox 数据访问对象。
     */
    private final RefundOutboxMapper mapper;

    /**
     * JSON 序列化器，与销量事件共用同一 Jackson 配置。
     */
    private final ObjectMapper json;

    /**
     * 注入 outbox Mapper 与 JSON 序列化器。
     *
     * @param mapper 退款事件 outbox 数据访问对象
     * @param json   JSON 序列化器
     */
    public RefundOutboxWriter(RefundOutboxMapper mapper, ObjectMapper json) {
        this.mapper = mapper;
        this.json = json;
    }

    /**
     * 把本次退款成功事实写入本地 outbox。
     *
     * @param refund 已置为 SUCCESS 的退款单
     * @param order  退款所属订单，用于读取下单窗口快照
     * @throws BusinessException 退款单或订单快照不完整时抛出冲突异常，触发外层退款事务回滚
     * @throws IllegalStateException 事件序列化或插入失败时抛出，触发外层退款事务回滚
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(OrderRefundDO refund, OrderDO order) {
        if (refund == null || order == null || !"SUCCESS".equals(refund.getStatus())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "退款事件缺少已确认的退款事实");
        }
        // 退款完成时间取本地事务内当前时刻；只用于区间归属，不参与任何资金计算。
        OrderRefundedEvent event = OrderRefundedEvent.of(refund, order, LocalDateTime.now());
        if (!event.valid()) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "退款事件快照格式不正确");
        }
        try {
            if (mapper.insert(event.eventId(), refund.getRefundId(), json.writeValueAsString(event)) != 1) {
                throw new IllegalStateException("退款事件保存失败");
            }
        } catch (JacksonException exception) {
            throw new IllegalStateException("退款事件编码失败", exception);
        }
    }
}
