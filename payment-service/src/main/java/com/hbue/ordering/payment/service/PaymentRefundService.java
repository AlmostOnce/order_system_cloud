package com.hbue.ordering.payment.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.payment.model.PaymentDO;
import com.hbue.ordering.payment.vo.PaymentRefundFactVO;

import java.math.BigDecimal;

/**
 * 支付退款门禁：确认成功余额支付后，交给用户服务按真实扣款幂等入账。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface PaymentRefundService extends IService<PaymentDO> {
    PaymentRefundFactVO fact(Long orderId);

    String refund(Long orderId, String refundNo, BigDecimal amount);
}
