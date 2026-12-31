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
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端支付单只读查询测试。
 *
 * <p>覆盖三条边界：系统管理员的平台级只读权限、总经理按数据范围收敛、
 * 以及越权与订单不存在都表现为 404（避免用错误码探测订单存在性）。</p>
 */
@ExtendWith(MockitoExtension.class)
class PaymentAdminQueryServiceTest {

    private static final Long OPERATOR_ID = 17L;
    private static final Long ORDER_ID = 501L;
    private static final Long WINDOW_ID = 3L;
    private static final String SYSTEM_ADMIN = "SYSTEM_ADMIN";
    private static final String GENERAL_MANAGER = "GENERAL_MANAGER";

    @Mock
    private PaymentMapper paymentMapper;

    @Mock
    private OrderInternalClient orderInternalClient;

    @Mock
    private DataScopeService dataScopeService;

    private PaymentAdminQueryService paymentAdminQueryService;

    @BeforeEach
    void setUp() {
        paymentAdminQueryService = new PaymentAdminQueryServiceImpl(
                paymentMapper,
                orderInternalClient,
                dataScopeService
        );
    }

    /**
     * 系统管理员是平台级只读角色，不受业务数据范围约束，
     * 因此不应触发档口范围判定。
     */
    @Test
    void shouldListAllPaymentsForSystemAdminWithoutScopeCheck() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order(WINDOW_ID)));
        when(paymentMapper.selectAdminListByOrderId(ORDER_ID))
                .thenReturn(List.of(payment(1L, "PAY001", "SUCCESS"), payment(2L, "PAY002", "CLOSED")));

        List<PaymentAdminRecordVO> records = paymentAdminQueryService.listOrderPayments(
                PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(SYSTEM_ADMIN)),
                ORDER_ID
        );

        assertEquals(2, records.size());
        assertEquals("PAY001", records.get(0).getPaymentNo());
        assertEquals("SUCCESS", records.get(0).getStatus());
        assertEquals("CLOSED", records.get(1).getStatus());
        verify(dataScopeService, never()).canAccessWindow(anyLong(), anyLong());
    }

    /**
     * 总经理在档口范围内时正常返回支付单。
     */
    @Test
    void shouldListPaymentsWhenScopeCoversWindow() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order(WINDOW_ID)));
        when(dataScopeService.canAccessWindow(OPERATOR_ID, WINDOW_ID)).thenReturn(true);
        when(paymentMapper.selectAdminListByOrderId(ORDER_ID))
                .thenReturn(List.of(payment(1L, "PAY001", "SUCCESS")));

        List<PaymentAdminRecordVO> records = paymentAdminQueryService.listOrderPayments(
                PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(GENERAL_MANAGER)),
                ORDER_ID
        );

        assertEquals(1, records.size());
        assertEquals(new BigDecimal("18.50"), records.get(0).getAmount());
    }

    /**
     * 越权与订单不存在对外表现一致：都返回 404「订单不存在」。
     */
    @Test
    void shouldRejectOutOfScopeOrderAsNotFound() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order(WINDOW_ID)));
        when(dataScopeService.canAccessWindow(OPERATOR_ID, WINDOW_ID)).thenReturn(false);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> paymentAdminQueryService.listOrderPayments(
                        PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(GENERAL_MANAGER)),
                        ORDER_ID
                )
        );

        assertEquals(CommonErrorCode.NOT_FOUND.code(), exception.getErrorCode().code());
        assertEquals("订单不存在", exception.getMessage());
        verify(paymentMapper, never()).selectAdminListByOrderId(anyLong());
    }

    /**
     * 订单缺少档口归属时按不可见处理：无法确认归属不能放行。
     */
    @Test
    void shouldRejectOrderWithoutWindowAsNotFound() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order(null)));

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> paymentAdminQueryService.listOrderPayments(
                        PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(GENERAL_MANAGER)),
                        ORDER_ID
                )
        );

        assertEquals(CommonErrorCode.NOT_FOUND.code(), exception.getErrorCode().code());
        verify(dataScopeService, never()).canAccessWindow(anyLong(), anyLong());
    }

    /**
     * 订单存在但没有支付单时返回空列表，不按不存在处理。
     */
    @Test
    void shouldReturnEmptyListWhenOrderHasNoPayment() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order(WINDOW_ID)));
        when(paymentMapper.selectAdminListByOrderId(ORDER_ID)).thenReturn(List.of());

        List<PaymentAdminRecordVO> records = paymentAdminQueryService.listOrderPayments(
                PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(SYSTEM_ADMIN)),
                ORDER_ID
        );

        assertTrue(records.isEmpty());
    }

    /**
     * 订单服务不可用时按 503 失败，不能解释成「订单不存在」或「没有支付单」。
     */
    @Test
    void shouldFailWhenOrderServiceUnavailable() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenThrow(feignServiceUnavailable());

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> paymentAdminQueryService.listOrderPayments(
                        PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(SYSTEM_ADMIN)),
                        ORDER_ID
                )
        );

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), exception.getErrorCode().code());
    }

    /**
     * 订单编号必须为正整数，避免非法编号进入跨服务调用。
     */
    @Test
    void shouldRejectNonPositiveOrderId() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> paymentAdminQueryService.listOrderPayments(
                        PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(SYSTEM_ADMIN)),
                        0L
                )
        );

        assertEquals(CommonErrorCode.BAD_REQUEST.code(), exception.getErrorCode().code());
        verify(orderInternalClient, never()).getOrder(anyLong());
    }

    /**
     * 未登录或登录信息缺失时拒绝，不做任何查询。
     */
    @Test
    void shouldRejectMissingOperator() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> paymentAdminQueryService.listOrderPayments(
                        PaymentAdminOperatorScope.of(null, List.of(SYSTEM_ADMIN)),
                        ORDER_ID
                )
        );

        assertEquals(CommonErrorCode.UNAUTHORIZED.code(), exception.getErrorCode().code());
    }

    /**
     * 管理端只读视图不得包含付款人字段：付款人属于学生个人信息。
     */
    @Test
    void shouldNotExposeUserIdInAdminView() {
        assertFalse(
                Arrays.stream(PaymentAdminRecordVO.class.getDeclaredFields())
                        .map(Field::getName)
                        .anyMatch("userId"::equals),
                "管理端支付单视图不应暴露付款人编号"
        );
    }

    /**
     * 回调次数与失败原因要带到管理端，供掉单排障使用。
     */
    @Test
    void shouldExposeNotifyCountAndFailReason() {
        when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order(WINDOW_ID)));
        when(paymentMapper.selectAdminListByOrderId(ORDER_ID))
                .thenReturn(List.of(payment(1L, "PAY001", "FAILED")));

        PaymentAdminRecordVO record = paymentAdminQueryService.listOrderPayments(
                PaymentAdminOperatorScope.of(OPERATOR_ID, List.of(SYSTEM_ADMIN)),
                ORDER_ID
        ).get(0);

        assertEquals(3, record.getNotifyCount());
        assertEquals("渠道通知支付失败", record.getFailReason());
        assertNull(record.getSuccessTime());
    }

    /**
     * 构造下游 5xx 对应的 Feign 异常。
     *
     * <p>真实链路里下游 4xx 已由 RemoteErrorDecoder 还原成业务异常直接冒泡，
     * 只有 5xx 与传输故障才会以 FeignException 进入服务的 catch 分支。</p>
     *
     * @return 服务不可用异常
     */
    private FeignException feignServiceUnavailable() {
        Response response = Response.builder()
                .status(503)
                .reason("Service Unavailable")
                .request(Request.create(
                        Request.HttpMethod.GET,
                        "http://order-service/internal/orders/" + ORDER_ID,
                        Collections.emptyMap(),
                        null,
                        StandardCharsets.UTF_8,
                        null
                ))
                .build();
        return FeignException.errorStatus("order-service", response);
    }

    /**
     * 构造订单内部信息。
     *
     * @param windowId 订单所属档口 ID，可空
     * @return 订单内部信息
     */
    private OrderInternalDTO order(Long windowId) {
        OrderInternalDTO order = new OrderInternalDTO();
        order.setOrderId(ORDER_ID);
        order.setOrderNo("ORD20261230001");
        order.setUserId(88L);
        order.setWindowId(windowId);
        order.setTotalAmount(new BigDecimal("18.50"));
        order.setPayableAmount(new BigDecimal("18.50"));
        order.setStatus("已支付");
        return order;
    }

    /**
     * 构造支付单记录。
     *
     * @param paymentId 支付单 ID
     * @param paymentNo 支付单号
     * @param status    支付单状态
     * @return 支付单记录
     */
    private PaymentDO payment(Long paymentId, String paymentNo, String status) {
        PaymentDO payment = new PaymentDO();
        payment.setPaymentId(paymentId);
        payment.setPaymentNo(paymentNo);
        payment.setOrderId(ORDER_ID);
        payment.setOrderNo("ORD20261230001");
        payment.setUserId(88L);
        payment.setChannelCode("MOCK");
        payment.setAmount(new BigDecimal("18.50"));
        payment.setStatus(status);
        payment.setNotifyCount(3);
        payment.setFailReason("FAILED".equals(status) ? "渠道通知支付失败" : null);
        payment.setCreatedAt(LocalDateTime.of(2026, 12, 30, 10, 0));
        return payment;
    }
}
