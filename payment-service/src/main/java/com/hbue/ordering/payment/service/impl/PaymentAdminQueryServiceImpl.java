package com.hbue.ordering.payment.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.payment.dto.OrderInternalDTO;
import com.hbue.ordering.payment.feign.OrderInternalClient;
import com.hbue.ordering.payment.mapper.PaymentMapper;
import com.hbue.ordering.payment.model.PaymentDO;
import com.hbue.ordering.payment.service.PaymentAdminOperatorScope;
import com.hbue.ordering.payment.service.PaymentAdminQueryService;
import com.hbue.ordering.payment.vo.PaymentAdminRecordVO;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 管理端支付单只读查询实现。
 *
 * <p>查询链路：先向订单服务确认订单存在并取得其所属档口，再按操作者的数据范围
 * 判定该订单是否可见，最后读取本库支付单。角色门禁在控制器层完成，
 * 本层负责「这条数据你能不能碰」，两者必须同时成立。</p>
 *
 * <p>订单与支付单都是私有数据：越权与不存在对外表现一致，统一按 404 处理，
 * 避免通过错误码探测订单是否存在。依赖服务不可用时按 503 失败，
 * 绝不把查询失败当成「没有支付单」放行。</p>
 *
 * <p>本类不提供任何写操作：支付状态只能由渠道回调驱动，管理端不得绕过该约束。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Service
public class PaymentAdminQueryServiceImpl implements PaymentAdminQueryService {

    /**
     * 日志对象。
     */
    private static final Logger log =
            LoggerFactory.getLogger(PaymentAdminQueryServiceImpl.class);

    /**
     * 统一成功码。
     */
    private static final String SUCCESS_CODE = "COMMON_000";

    /**
     * 支付单数据访问接口。
     */
    private final PaymentMapper paymentMapper;

    /**
     * 订单服务内部客户端，用于确认订单存在与所属档口。
     */
    private final OrderInternalClient orderInternalClient;

    /**
     * 数据范围判定服务。
     */
    private final DataScopeService dataScopeService;

    /**
     * 创建管理端支付只读查询实现。
     *
     * @param paymentMapper        支付单数据访问接口
     * @param orderInternalClient  订单服务内部客户端
     * @param dataScopeService     数据范围判定服务
     */
    public PaymentAdminQueryServiceImpl(
            PaymentMapper paymentMapper,
            OrderInternalClient orderInternalClient,
            DataScopeService dataScopeService
    ) {
        this.paymentMapper = paymentMapper;
        this.orderInternalClient = orderInternalClient;
        this.dataScopeService = dataScopeService;
    }

    /**
     * 查询指定订单的全部支付单。
     *
     * @param operator 操作者身份
     * @param orderId  订单 ID
     * @return 支付单只读视图列表
     */
    @Override
    public List<PaymentAdminRecordVO> listOrderPayments(
            PaymentAdminOperatorScope operator,
            Long orderId
    ) {
        if (operator == null || operator.operatorId() == null || operator.operatorId() <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "未登录或登录已过期");
        }
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单 ID 必须为正整数");
        }

        OrderInternalDTO order = loadOrder(orderId);
        if (!operator.hasSystemAdmin() && !canSeeOrder(operator.operatorId(), order)) {
            // 越权与订单不存在对外表现一致：都用「订单不存在」，
            // 否则调用方能靠错误码差异判断某个订单编号是否真实存在。
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "订单不存在");
        }

        List<PaymentDO> payments = paymentMapper.selectAdminListByOrderId(orderId);
        if (payments == null || payments.isEmpty()) {
            return List.of();
        }
        List<PaymentAdminRecordVO> result = new ArrayList<>(payments.size());
        for (PaymentDO payment : payments) {
            result.add(PaymentAdminRecordVO.from(payment));
        }
        return List.copyOf(result);
    }

    /**
     * 判断操作者的数据范围是否覆盖该订单所属档口。
     *
     * <p>订单缺少档口归属时按不可见处理：无法确认归属就放行，等于把范围校验降级为放行。</p>
     *
     * @param operatorId 操作者内部用户 ID
     * @param order      订单内部信息
     * @return 可见时返回 true
     */
    private boolean canSeeOrder(Long operatorId, OrderInternalDTO order) {
        Long windowId = order == null ? null : order.getWindowId();
        if (windowId == null || windowId <= 0) {
            return false;
        }
        // 范围事实不可确认时 canAccessWindow 会抛服务不可用，这里不放行。
        return dataScopeService.canAccessWindow(operatorId, windowId);
    }

    /**
     * 查询订单内部信息，用于确认订单存在并取得所属档口。
     *
     * <p>下游 4xx（如订单不存在）已由 RemoteErrorDecoder 还原成携带原码与文案的
     * 业务异常并直接冒泡；这里只处理 5xx 与传输故障，按服务不可用拒绝，
     * 不能把依赖故障解释成「订单不存在」。</p>
     *
     * @param orderId 订单 ID
     * @return 订单内部信息
     */
    private OrderInternalDTO loadOrder(Long orderId) {
        ApiResponse<OrderInternalDTO> response;
        try {
            response = orderInternalClient.getOrder(orderId);
        } catch (FeignException exception) {
            log.warn("查询订单内部信息失败，orderId={}", orderId, exception);
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    "订单服务暂时不可用，无法确认订单可见范围"
            );
        }
        if (response == null
                || !SUCCESS_CODE.equals(response.getCode())
                || response.getData() == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "订单不存在");
        }
        return response.getData();
    }
}
