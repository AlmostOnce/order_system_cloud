package com.hbue.ordering.payment.service;

import com.hbue.ordering.payment.vo.PaymentAdminRecordVO;

import java.util.List;

/**
 * 管理端支付单只读查询服务契约。
 *
 * <p>只提供按订单读取支付单的能力，不提供关单、补偿重推或人工改状态等写操作；
 * 支付状态只能由渠道回调驱动，管理端不得绕过该约束。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public interface PaymentAdminQueryService {

    /**
     * 查询指定订单的全部支付单。
     *
     * <p>查询前先确认订单存在，再按操作者的数据范围判定订单是否可见：
     * 订单与支付单都是私有数据，越权与不存在对外表现一致，均按 404 处理。</p>
     *
     * @param operator 操作者身份
     * @param orderId  订单 ID
     * @return 支付单只读视图列表；订单存在但没有支付单时返回空列表
     * @throws com.hbue.ordering.common.core.exception.BusinessException 订单不存在或越权、
     *                                                                   依赖服务不可用时抛出
     */
    List<PaymentAdminRecordVO> listOrderPayments(PaymentAdminOperatorScope operator, Long orderId);
}
