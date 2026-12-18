package com.hbue.ordering.payment.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.payment.mapper.PaymentMapper;
import com.hbue.ordering.payment.model.PaymentDO;
import com.hbue.ordering.payment.service.PaymentRefundService;
import com.hbue.ordering.payment.vo.PaymentRefundFactVO;
import com.hbue.ordering.user.api.client.UserBalanceInternalClient;
import com.hbue.ordering.user.api.dto.BalanceRefundCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 支付单保留SUCCESS这一支付事实；退款事实单独记账，不把部分退款篡改成支付失败。
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 */
@Service
public class PaymentRefundServiceImpl extends ServiceImpl<PaymentMapper, PaymentDO> implements PaymentRefundService {

    /**
     * 本类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(PaymentRefundServiceImpl.class);

    /**
     * 退款执行的审计动作码。
     */
    private static final String AUDIT_REFUND_EXECUTE = "REFUND_EXECUTE";

    /**
     * 资金类审计的目标类型。
     */
    private static final String AUDIT_TARGET_REFUND = "REFUND";

    private final PaymentMapper payments;
    private final UserBalanceInternalClient users;
    private final String token;

    /**
     * 审计记录器。
     *
     * <p>退款由订单服务的重试任务驱动，调用链上没有用户认证上下文，只能手动记录并
     * 显式传入支付单上的用户 ID。构造注入即可：本类没有需要保留旧签名的单元测试。</p>
     */
    private final ManagementAuditLogger auditLogger;

    public PaymentRefundServiceImpl(PaymentMapper payments, UserBalanceInternalClient users,
                                    @Value("${internal.scope.token:}") String token,
                                    ManagementAuditLogger auditLogger) {
        this.payments = payments;
        this.users = users;
        this.token = token;
        this.auditLogger = auditLogger;
    }

    /**
     * 只支持实际余额渠道；MOCK没有原始扣款，不能凭它向账户凭空发钱。
     */
    private PaymentDO paid(Long orderId) {
        if (orderId == null || orderId <= 0) throw bad("订单编号无效");
        PaymentDO row = payments.selectOne(new QueryWrapper<PaymentDO>().eq("order_id", orderId).eq("status", "SUCCESS").orderByDesc("payment_id").last("LIMIT 1"));
        if (row == null || !"BALANCE".equals(row.getChannelCode()) || row.getPaidAmount() == null || row.getPaidAmount().signum() <= 0)
            throw bad("当前订单没有支持退款的余额支付记录");
        return row;
    }

    /**
     * 只返回已确认余额实付，不暴露支付明细或信任订单请求体提供的收款人。
     */
    @Override
    public PaymentRefundFactVO fact(Long orderId) {
        PaymentDO row = paid(orderId);
        return new PaymentRefundFactVO(row.getUserId(), row.getPaidAmount(), row.getChannelCode());
    }

    /**
     * 不包裹跨服务数据库事务；下游超时由订单退款任务同号重试，用户流水是入账权威。
     */
    @Override
    public String refund(Long orderId, String refundNo, BigDecimal amount) {
        PaymentDO row = paid(orderId);
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2 || amount.compareTo(row.getPaidAmount()) > 0) {
            // 金额非法属于业务拒绝，也要留痕：反复出现的非法退款请求可能意味着调用方算错账。
            auditRefund(row, refundNo, amount, false, CommonErrorCode.CONFLICT.code());
            throw bad("退款金额无效");
        }

        // 下游调用可能超时或抛 Feign 异常，失败同样要记录，否则只能看到订单侧的重试日志，
        // 无法判断究竟是「没调通」还是「调通了但入账未确认」。
        ApiResponse<String> result;
        try {
            result = users.refund(row.getUserId(), token,
                    new BalanceRefundCommand(row.getPaymentNo(), refundNo, amount));
        } catch (RuntimeException ex) {
            auditRefund(row, refundNo, amount, false, ex.getClass().getSimpleName());
            throw ex;
        }

        if (!isRefundConfirmed(result, refundNo)) {
            auditRefund(row, refundNo, amount, false, CommonErrorCode.SERVICE_UNAVAILABLE.code());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "退款入账尚未确认");
        }

        // 入账确认后才记成功：退款事实以用户流水为权威，不能凭调用返回就宣告成功。
        auditRefund(row, refundNo, amount, true, null);
        return refundNo;
    }

    /**
     * 判断用户服务是否确认了本次退款入账。
     *
     * <p>成功条件必须同时满足：响应非空、业务码为成功、返回的退款单号与请求一致。
     * 只看业务码不够——幂等重放可能返回其它退款单，单号一致才能证明这一次真的入账。</p>
     *
     * @param result   用户服务响应
     * @param refundNo 本次退款单号
     * @return 确认入账时为 true
     */
    private static boolean isRefundConfirmed(ApiResponse<String> result, String refundNo) {
        if (result == null) {
            return false;
        }
        return "COMMON_000".equals(result.getCode()) && refundNo.equals(result.getData());
    }

    /**
     * 记录一次退款审计。
     *
     * <p>审计失败只打 WARN：退款本身已经发生，不能因为审计组件异常让重试任务反复执行，
     * 那会把一次退款放大成多次入账尝试。</p>
     *
     * @param row       原支付单
     * @param refundNo  退款单号
     * @param amount    退款金额
     * @param success   是否成功
     * @param errorCode 失败时的错误码
     */
    private void auditRefund(PaymentDO row, String refundNo, BigDecimal amount,
                             boolean success, String errorCode) {
        if (auditLogger == null) {
            return;
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("orderId", row.getOrderId());
        after.put("paymentNo", row.getPaymentNo());
        after.put("amount", amount);
        try {
            auditLogger.record(row.getUserId(), AUDIT_REFUND_EXECUTE, AUDIT_TARGET_REFUND,
                    refundNo, null, after, success, errorCode);
        } catch (RuntimeException ex) {
            log.warn("退款审计记录失败 refundNo={} orderId={}", refundNo, row.getOrderId(), ex);
        }
    }

    private BusinessException bad(String text) {
        return new BusinessException(CommonErrorCode.CONFLICT, text);
    }
}
