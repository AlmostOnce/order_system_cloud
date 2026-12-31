package com.hbue.ordering.payment.service.impl;

import tools.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.feign.RemoteErrorDecoder;
import com.hbue.ordering.order.api.dto.OrderPaidCommand;
import com.hbue.ordering.order.api.error.OrderErrorCode;
import com.hbue.ordering.payment.channel.BalancePaymentChannel;
import com.hbue.ordering.payment.channel.MockChannelNotifier;
import com.hbue.ordering.payment.channel.PaymentChannel;
import com.hbue.ordering.payment.channel.PaymentChannelRegistry;
import com.hbue.ordering.payment.dto.OrderInternalDTO;
import com.hbue.ordering.payment.dto.request.ChannelNotifyRequest;
import com.hbue.ordering.payment.dto.request.PaymentCreateRequest;
import com.hbue.ordering.payment.feign.OrderInternalClient;
import com.hbue.ordering.payment.mapper.PaymentMapper;
import com.hbue.ordering.payment.model.PaymentDO;
import com.hbue.ordering.payment.service.PaymentService;
import com.hbue.ordering.payment.vo.PaymentCloseResult;
import com.hbue.ordering.payment.vo.PaymentCreateVO;
import com.hbue.ordering.payment.vo.PaymentStatusVO;
import com.hbue.ordering.user.api.client.UserBalanceInternalClient;
import com.hbue.ordering.user.api.dto.UserBalanceDeductCommand;
import com.hbue.ordering.user.api.error.UserErrorCode;
import com.hbue.ordering.user.api.vo.UserBalanceDeductResultVO;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 支付核心流程测试：创建支付单幂等、渠道路由、余额同步结算、
 * 回调验签、金额校验、回调重放与迟到通知的幂等处理、订单推进编排。
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceImplTest {

    private static final Long USER_ID = 17L;
    private static final Long ORDER_ID = 501L;
    private static final String PAYMENT_NO = "PAY202610120001AABBCCDD";
    private static final BigDecimal ORDER_AMOUNT = new BigDecimal("18.50");
    private static final String INTERNAL_SCOPE_TOKEN = "internal_scope_token_test";

    @Mock
    private OrderInternalClient orderInternalClient;

    @Mock
    private PaymentChannel paymentChannel;

    @Mock
    private MockChannelNotifier mockChannelNotifier;

    @Mock
    private UserBalanceInternalClient userBalanceInternalClient;

    @Mock
    private PaymentMapper paymentMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private com.hbue.ordering.payment.service.PaymentOrderGateService paymentGate;
    private PaymentService paymentService;

    @BeforeEach
    void setUp() {
        when(paymentChannel.channelCode()).thenReturn("MOCK");
        org.mockito.Mockito.lenient().when(orderInternalClient.getOrder(ORDER_ID)).thenReturn(ApiResponse.success(order("待支付", USER_ID)));
        PaymentChannelRegistry channelRegistry = new PaymentChannelRegistry(
                List.of(paymentChannel, new BalancePaymentChannel())
        );
        paymentService = new PaymentServiceImpl(
                orderInternalClient,
                channelRegistry,
                mockChannelNotifier,
                userBalanceInternalClient,
                INTERNAL_SCOPE_TOKEN
        );
        ReflectionTestUtils.setField(paymentService, "paymentGate", paymentGate);
        org.mockito.Mockito.lenient().when(paymentGate.whileOpen(any(), any())).thenAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(1)).get());
        ReflectionTestUtils.setField(paymentService, "baseMapper", paymentMapper);
    }

    // ---------- 创建支付单 ----------

    @Test
    void shouldCreatePaymentWithOrderSnapshotAmount() {
        stubOrder(order("待支付", USER_ID));
        when(paymentMapper.selectActiveByOrderId(ORDER_ID)).thenReturn(null);
        when(paymentMapper.insert(any(PaymentDO.class))).thenReturn(1);
        when(paymentChannel.createPayment(any(PaymentDO.class)))
                .thenReturn(new PaymentChannel.ChannelPaymentCreation(
                        "MOCK001",
                        "http://127.0.0.1:9101/mock/channel/checkout/x",
                        "mockpay://pay?paymentNo=x"
                ));

        // 请求未指定渠道时按缺省 MOCK 处理。
        PaymentCreateVO vo = paymentService.createPayment(
                USER_ID, createRequest(null)
        );

        assertEquals(0, ORDER_AMOUNT.compareTo(vo.getAmount()));
        assertTrue(vo.getPaymentNo().startsWith("PAY"));
        assertEquals("MOCK", vo.getChannelCode());
        assertEquals("http://127.0.0.1:9101/mock/channel/checkout/x",
                vo.getCheckoutUrl());
        verify(paymentMapper).insert(any(PaymentDO.class));
    }

    /**
     * 支付单金额必须使用订单优惠后的应付快照，不能重新按商品原价扣款。
     */
    @Test
    void shouldCreatePaymentUsingDiscountedPayableAmount() {
        OrderInternalDTO discountedOrder = order("待支付", USER_ID);
        discountedOrder.setDiscountAmount(new BigDecimal("3.50"));
        discountedOrder.setPayableAmount(new BigDecimal("15.00"));
        stubOrder(discountedOrder);
        when(paymentMapper.selectActiveByOrderId(ORDER_ID)).thenReturn(null);
        when(paymentMapper.insert(any(PaymentDO.class))).thenReturn(1);
        when(paymentChannel.createPayment(any(PaymentDO.class)))
                .thenReturn(new PaymentChannel.ChannelPaymentCreation(
                        "MOCK001",
                        "http://127.0.0.1:9101/mock/channel/checkout/x",
                        "mockpay://pay?paymentNo=x"
                ));

        PaymentCreateVO vo = paymentService.createPayment(USER_ID, createRequest(null));

        assertEquals(0, new BigDecimal("15.00").compareTo(vo.getAmount()));
        ArgumentCaptor<PaymentDO> paymentCaptor = ArgumentCaptor.forClass(PaymentDO.class);
        verify(paymentMapper).insert(paymentCaptor.capture());
        assertEquals(0, new BigDecimal("15.00").compareTo(paymentCaptor.getValue().getAmount()));
    }

    @Test
    void shouldRejectCreateWithUnsupportedChannel() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.createPayment(
                        USER_ID, createRequest("WECHAT")
                ));

        assertEquals(
                CommonErrorCode.BAD_REQUEST.code(),
                exception.getErrorCode().code()
        );
        verify(paymentMapper, never()).insert(any(PaymentDO.class));
    }

    @Test
    void shouldRejectCreateWhenOrderMissing() {
        when(orderInternalClient.getOrder(ORDER_ID))
                .thenReturn(ApiResponse.success(null));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.createPayment(
                        USER_ID, createRequest(null)
                ));

        assertEquals(
                CommonErrorCode.NOT_FOUND.code(),
                exception.getErrorCode().code()
        );
    }

    @Test
    void shouldHideOtherUsersOrderAsNotFound() {
        stubOrder(order("待支付", 999L));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.createPayment(
                        USER_ID, createRequest(null)
                ));

        assertEquals(
                CommonErrorCode.NOT_FOUND.code(),
                exception.getErrorCode().code()
        );
        verify(paymentMapper, never()).insert(any(PaymentDO.class));
    }

    @Test
    void shouldRejectCreateWhenOrderNotPendingPayment() {
        // 非待支付订单在访问支付表前即拒绝，不设置不会调用的活跃支付查询桩。
        stubOrder(order("已取消", USER_ID));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.createPayment(
                        USER_ID, createRequest(null)
                ));

        assertEquals(
                OrderErrorCode.ORDER_STATUS_CHANGED.code(),
                exception.getErrorCode().code()
        );
        verify(paymentMapper, never()).insert(any(PaymentDO.class));
    }

    @Test
    void shouldReturnExistingActivePaymentIdempotently() {
        stubOrder(order("待支付", USER_ID));
        PaymentDO active = payment("CREATED");
        when(paymentMapper.selectActiveByOrderId(ORDER_ID)).thenReturn(active);
        when(paymentChannel.createPayment(active))
                .thenReturn(new PaymentChannel.ChannelPaymentCreation(
                        "MOCK001", "url", "qr"
                ));

        PaymentCreateVO vo = paymentService.createPayment(
                USER_ID, createRequest(null)
        );

        assertEquals(PAYMENT_NO, vo.getPaymentNo());
        verify(paymentMapper, never()).insert(any(PaymentDO.class));
    }

    @Test
    void shouldReturnConcurrentWinnerOnDuplicateKey() {
        stubOrder(order("待支付", USER_ID));
        when(paymentMapper.selectActiveByOrderId(ORDER_ID))
                .thenReturn(null)
                .thenReturn(payment("CREATED"));
        when(paymentMapper.insert(any(PaymentDO.class)))
                .thenThrow(new DuplicateKeyException("uk_payments_order_active"));
        when(paymentChannel.createPayment(any(PaymentDO.class)))
                .thenReturn(new PaymentChannel.ChannelPaymentCreation(
                        "MOCK001", "url", "qr"
                ));

        PaymentCreateVO vo = paymentService.createPayment(
                USER_ID, createRequest(null)
        );

        assertEquals(PAYMENT_NO, vo.getPaymentNo());
    }

    // ---------- 余额渠道同步结算 ----------

    @Test
    void shouldSettleBalancePaymentAndAdvanceOrder() {
        stubOrder(order("待支付", USER_ID));
        when(paymentMapper.selectActiveByOrderId(ORDER_ID)).thenReturn(null);
        when(paymentMapper.insert(any(PaymentDO.class))).thenReturn(1);
        when(userBalanceInternalClient.deduct(
                eq(USER_ID), eq(INTERNAL_SCOPE_TOKEN),
                any(UserBalanceDeductCommand.class)
        )).thenReturn(ApiResponse.success(idempotentFalse()));
        when(paymentMapper.markSuccessIfCreated(
                anyString(), eq(ORDER_AMOUNT), anyString()
        )).thenReturn(1);
        when(orderInternalClient.markPaid(eq(ORDER_ID), any(OrderPaidCommand.class)))
                .thenReturn(ApiResponse.success(null));
        when(paymentMapper.selectByPaymentNo(anyString()))
                .thenReturn(balancePayment("SUCCESS"));

        PaymentCreateVO vo = paymentService.createPayment(
                USER_ID, balanceRequest("pay-pass-123456")
        );

        assertEquals(BalancePaymentChannel.CHANNEL_CODE, vo.getChannelCode());
        assertEquals("SUCCESS", vo.getStatus());
        // 余额渠道为同步结算，不返回收银台凭证。
        assertNull(vo.getCheckoutUrl());
        assertNull(vo.getQrCodeContent());
        verify(userBalanceInternalClient).deduct(
                eq(USER_ID), eq(INTERNAL_SCOPE_TOKEN),
                any(UserBalanceDeductCommand.class)
        );
        verify(orderInternalClient).markPaid(eq(ORDER_ID), any(OrderPaidCommand.class));
    }

    @Test
    void shouldRejectBalancePaymentWhenBalanceInsufficient() {
        stubOrder(order("待支付", USER_ID));
        when(paymentMapper.selectActiveByOrderId(ORDER_ID)).thenReturn(null);
        when(paymentMapper.insert(any(PaymentDO.class))).thenReturn(1);
        when(userBalanceInternalClient.deduct(
                eq(USER_ID), eq(INTERNAL_SCOPE_TOKEN),
                any(UserBalanceDeductCommand.class)
        )).thenThrow(remoteBusinessFailure(
                UserErrorCode.BALANCE_NOT_ENOUGH.code(), 409, "余额不足，请先充值"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.createPayment(
                        USER_ID, balanceRequest("pay-pass-123456")
                ));

        // 余额不足必须把 user 域的码原样带到学生端：这是充值入口能否自动弹出的唯一判据。
        assertEquals(
                UserErrorCode.BALANCE_NOT_ENOUGH.code(),
                exception.getErrorCode().code()
        );
        assertEquals("余额不足，请先充值", exception.getMessage());
        // 扣款失败时支付单保持 CREATED，不得标记成功、不得推进订单。
        verify(paymentMapper, never()).markSuccessIfCreated(
                anyString(), any(), anyString()
        );
        verify(orderInternalClient, never()).markPaid(any(), any());
    }

    @Test
    void shouldMapLockedPayPasswordToTooManyRequests() {
        stubOrder(order("待支付", USER_ID));
        when(paymentMapper.selectActiveByOrderId(ORDER_ID)).thenReturn(null);
        when(paymentMapper.insert(any(PaymentDO.class))).thenReturn(1);
        when(userBalanceInternalClient.deduct(
                eq(USER_ID), eq(INTERNAL_SCOPE_TOKEN),
                any(UserBalanceDeductCommand.class)
        )).thenThrow(remoteBusinessFailure(
                UserErrorCode.PAY_PASSWORD_LOCKED.code(), 429, "支付密码已锁定，请稍后再试"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.createPayment(
                        USER_ID, balanceRequest("wrong-pass")
                ));

        assertEquals(
                UserErrorCode.PAY_PASSWORD_LOCKED.code(),
                exception.getErrorCode().code()
        );
        verify(paymentMapper, never()).markSuccessIfCreated(
                anyString(), any(), anyString()
        );
    }

    // ---------- 渠道回调 ----------

    @Test
    void shouldRejectNotifyWithInvalidSignature() {
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"));
        stubSignatureVerify(false);

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "bad-signature"
        );

        assertEquals(CommonErrorCode.UNAUTHORIZED.code(), response.getCode());
        verify(paymentMapper, never()).touchNotify(anyString());
    }

    @Test
    void shouldRejectNotifyForUnknownPayment() {
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO)).thenReturn(null);

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "sig"
        );

        assertEquals(CommonErrorCode.NOT_FOUND.code(), response.getCode());
        verify(paymentMapper, never()).touchNotify(anyString());
    }

    @Test
    void shouldRejectNotifyWithMismatchedAmount() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"));

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("0.01", "SUCCESS"), "sig"
        );

        assertEquals(CommonErrorCode.CONFLICT.code(), response.getCode());
        verify(paymentMapper).touchNotify(PAYMENT_NO);
        verify(paymentMapper, never()).markSuccessIfCreated(
                anyString(), any(), anyString()
        );
        verify(orderInternalClient, never()).markPaid(any(), any());
    }

    @Test
    void shouldMarkSuccessAndAdvanceOrderOnceOnFirstNotify() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"), payment("SUCCESS"));
        when(paymentMapper.markSuccessIfCreated(
                eq(PAYMENT_NO), any(), anyString()
        )).thenReturn(1);
        when(orderInternalClient.markPaid(eq(ORDER_ID), any(OrderPaidCommand.class)))
                .thenReturn(ApiResponse.success(null));

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "sig"
        );

        assertEquals(CommonErrorCode.SUCCESS.code(), response.getCode());
        verify(paymentMapper).touchNotify(PAYMENT_NO);
        verify(paymentMapper).markSuccessIfCreated(
                eq(PAYMENT_NO), eq(ORDER_AMOUNT), anyString()
        );
        verify(orderInternalClient).markPaid(eq(ORDER_ID), any(OrderPaidCommand.class));
    }

    @Test
    void shouldTreatDuplicatedSuccessNotifyIdempotently() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"))
                .thenReturn(payment("SUCCESS"), payment("SUCCESS"));
        when(paymentMapper.markSuccessIfCreated(
                eq(PAYMENT_NO), any(), anyString()
        )).thenReturn(0);

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "sig"
        );

        assertEquals(CommonErrorCode.SUCCESS.code(), response.getCode());
        verify(orderInternalClient).markPaid(eq(ORDER_ID), any(OrderPaidCommand.class));
    }

    @Test
    void shouldIgnoreLateSuccessNotifyForTerminalPayment() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"))
                .thenReturn(payment("FAILED"));
        when(paymentMapper.markSuccessIfCreated(
                eq(PAYMENT_NO), any(), anyString()
        )).thenReturn(0);

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "sig"
        );

        // 返回成功让渠道停止重试，但不推进订单。
        assertEquals(CommonErrorCode.SUCCESS.code(), response.getCode());
        verify(orderInternalClient, never()).markPaid(any(), any());
    }

    @Test
    void shouldMarkFailedWithoutAdvancingOrder() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"));
        when(paymentMapper.markFailedIfCreated(eq(PAYMENT_NO), anyString()))
                .thenReturn(1);

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "FAILED"), "sig"
        );

        assertEquals(CommonErrorCode.SUCCESS.code(), response.getCode());
        verify(paymentMapper).markFailedIfCreated(eq(PAYMENT_NO), anyString());
        verify(orderInternalClient, never()).markPaid(any(), any());
    }

    @Test
    void shouldKeepPaymentSuccessWhenOrderAdvanceThrows() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"), payment("SUCCESS"));
        when(paymentMapper.markSuccessIfCreated(
                eq(PAYMENT_NO), any(), anyString()
        )).thenReturn(1);
        when(orderInternalClient.markPaid(eq(ORDER_ID), any(OrderPaidCommand.class)))
                .thenThrow(feignServiceUnavailable());

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "sig"
        );

        // 支付事实保持 SUCCESS 不回滚，订单推进失败仅留痕人工处置。
        assertEquals(CommonErrorCode.SUCCESS.code(), response.getCode());
        verify(orderInternalClient).markPaid(eq(ORDER_ID), any(OrderPaidCommand.class));
    }

    @Test
    void shouldKeepPaymentSuccessWhenOrderRejectedConflict() {
        stubSignatureVerify(true);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO))
                .thenReturn(payment("CREATED"), payment("SUCCESS"));
        when(paymentMapper.markSuccessIfCreated(
                eq(PAYMENT_NO), any(), anyString()
        )).thenReturn(1);
        when(orderInternalClient.markPaid(eq(ORDER_ID), any(OrderPaidCommand.class)))
                .thenReturn(ApiResponse.failure(
                        CommonErrorCode.CONFLICT, "订单当前状态不允许执行该操作"
                ));

        ApiResponse<Void> response = paymentService.handleNotify(
                notify("18.50", "SUCCESS"), "sig"
        );

        assertEquals(CommonErrorCode.SUCCESS.code(), response.getCode());
    }

    // ---------- 状态查询 ----------

    @Test
    void shouldHideOtherUsersPaymentAsNotFound() {
        // 原按 paymentId 查询接口已于 G10 下线；归属隔离语义保留在按订单查询路径上。
        PaymentDO paymentDO = payment("SUCCESS");
        when(paymentMapper.selectLatestByOrderId(ORDER_ID)).thenReturn(paymentDO);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> paymentService.getLatestByOrder(999L, ORDER_ID));

        assertEquals(
                CommonErrorCode.NOT_FOUND.code(),
                exception.getErrorCode().code()
        );
    }

    @Test
    void shouldReturnLatestPaymentByOrder() {
        PaymentDO paymentDO = payment("SUCCESS");
        when(paymentMapper.selectLatestByOrderId(ORDER_ID)).thenReturn(paymentDO);

        PaymentStatusVO vo = paymentService.getLatestByOrder(USER_ID, ORDER_ID);

        assertEquals(PAYMENT_NO, vo.getPaymentNo());
        assertEquals("SUCCESS", vo.getStatus());
    }

    // ---------- 辅助方法 ----------

    /**
     * 构建创建支付单请求。
     */
    private PaymentCreateRequest createRequest(String channelCode) {
        PaymentCreateRequest request = new PaymentCreateRequest();
        request.setOrderId(ORDER_ID);
        request.setChannelCode(channelCode);
        return request;
    }

    /**
     * 构建余额渠道创建支付单请求。
     */
    private PaymentCreateRequest balanceRequest(String payPassword) {
        PaymentCreateRequest request = createRequest(
                BalancePaymentChannel.CHANNEL_CODE
        );
        request.setPayPassword(payPassword);
        return request;
    }

    /**
     * 构建非幂等重放的余额扣款结果。
     */
    private UserBalanceDeductResultVO idempotentFalse() {
        return UserBalanceDeductResultVO.builder()
                .userId(USER_ID)
                .bizRef(PAYMENT_NO)
                .amount(ORDER_AMOUNT)
                .balanceAfter(new BigDecimal("100.00"))
                .idempotent(false)
                .build();
    }

    /**
     * 构建余额渠道支付单。
     */
    private PaymentDO balancePayment(String status) {
        PaymentDO payment = payment(status);
        payment.setChannelCode(BalancePaymentChannel.CHANNEL_CODE);
        return payment;
    }

    /**
     * 桩定渠道验签结果。
     */
    private void stubSignatureVerify(boolean valid) {
        when(paymentChannel.verifyNotify(any(), anyString())).thenReturn(valid);
    }

    /**
     * 桩定订单内部信息响应。
     */
    private void stubOrder(OrderInternalDTO order) {
        when(orderInternalClient.getOrder(ORDER_ID))
                .thenReturn(ApiResponse.success(order));
    }

    /**
     * 构建订单内部信息。
     */
    private OrderInternalDTO order(String status, Long userId) {
        OrderInternalDTO order = new OrderInternalDTO();
        order.setOrderId(ORDER_ID);
        order.setPaymentExpiresAt(System.currentTimeMillis() + 900000);
        order.setOrderNo("ORD202610120001AABBCCDD");
        order.setUserId(userId);
        order.setTotalAmount(ORDER_AMOUNT);
        // 无优惠测试默认应付等于原价；单独优惠用例会覆盖为更低的服务端快照。
        order.setPayableAmount(ORDER_AMOUNT);
        order.setStatus(status);
        return order;
    }

    /**
     * 构建进行中支付单。
     */
    private PaymentDO payment(String status) {
        PaymentDO payment = new PaymentDO();
        payment.setPaymentId(9L);
        payment.setPaymentNo(PAYMENT_NO);
        payment.setOrderId(ORDER_ID);
        payment.setOrderNo("ORD202610120001AABBCCDD");
        payment.setUserId(USER_ID);
        payment.setChannelCode("MOCK");
        payment.setAmount(ORDER_AMOUNT);
        payment.setStatus(status);
        if ("SUCCESS".equals(status)) {
            // 成功支付时间来自持久化的支付事实，测试不以订单创建或更新时间替代它。
            payment.setSuccessTime(LocalDateTime.of(2026, 11, 13, 9, 30));
        }
        payment.setNotifyCount(0);
        return payment;
    }

    /**
     * 构建渠道通知请求。
     */
    private ChannelNotifyRequest notify(String paidAmount, String status) {
        ChannelNotifyRequest request = new ChannelNotifyRequest();
        request.setPaymentNo(PAYMENT_NO);
        request.setChannelTradeNo("MOCK001");
        request.setPaidAmount(paidAmount);
        request.setStatus(status);
        request.setTimestamp(System.currentTimeMillis());
        return request;
    }

    /**
     * 构建下游业务失败响应，并交给真实的全局解码器还原成业务异常。
     *
     * <p>这一步不能省：真实链路里下游 4xx 早已被 {@code RemoteErrorDecoder} 转成携带原码的
     * {@link com.hbue.ordering.common.core.exception.BusinessException}，只有 5xx 与传输故障
     * 才会以 FeignException 冒泡到服务的 catch 分支。用假 FeignException 直接代替 4xx，
     * 会让「余额不足」被断言成 503，与线上行为正好相反。</p>
     *
     * @param code    下游返回的业务错误码
     * @param status  下游返回的 HTTP 状态码
     * @param message 下游返回的提示文案
     * @return 解码后的业务异常
     */
    private BusinessException remoteBusinessFailure(String code, int status, String message) {
        Exception decoded = new RemoteErrorDecoder(new ObjectMapper())
                .decode("UserBalanceInternalClient#deduct", failureResponse(code, status, message));
        return (BusinessException) decoded;
    }

    /**
     * 构建下游失败响应（带统一响应体，供解码器读取码值与文案）。
     */
    private Response failureResponse(String code, int status, String message) {
        String body = "{\"code\":\"" + code + "\",\"message\":\""
                + message + "\",\"data\":null}";
        return Response.builder()
                .status(status)
                .reason("Business Failure")
                .request(Request.create(
                        Request.HttpMethod.POST,
                        "http://user-service/internal/users/17/balance/deduct",
                        Collections.emptyMap(),
                        null,
                        StandardCharsets.UTF_8,
                        null
                ))
                .body(body, StandardCharsets.UTF_8)
                .build();
    }

    /**
     * 构建 Feign 服务不可用异常。
     */
    private FeignException feignServiceUnavailable() {
        Response response = Response.builder()
                .status(503)
                .reason("Service Unavailable")
                .request(Request.create(
                        Request.HttpMethod.PATCH,
                        "http://order-service/internal/orders/501/paid",
                        Collections.emptyMap(),
                        null,
                        StandardCharsets.UTF_8,
                        null
                ))
                .build();
        return FeignException.errorStatus("order-service", response);
    }

    @Test
    void expiryRejectsEvenExistingActivePaymentBeforeDeduction() {
        var expired = order("待支付", USER_ID);
        expired.setPaymentExpiresAt(System.currentTimeMillis() - 1);
        stubOrder(expired);
        assertThrows(BusinessException.class, () -> paymentService.createPayment(USER_ID, createRequest("BALANCE")));
        verify(userBalanceInternalClient, never()).deduct(any(), anyString(), any());
    }

    @Test
    void successfulPaymentRetryRepairsOrderWithoutAnotherDeduction() {
        stubOrder(order("待支付", USER_ID));
        when(paymentMapper.selectSuccessByOrderId(ORDER_ID)).thenReturn(payment("SUCCESS"));
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO)).thenReturn(payment("SUCCESS"));
        paymentService.createPayment(USER_ID, createRequest("BALANCE"));
        verify(orderInternalClient).markPaid(eq(ORDER_ID), any(OrderPaidCommand.class));
        verify(userBalanceInternalClient, never()).deduct(any(), anyString(), any());
    }

    @Test
    void closeConsultsLedgerAndRecoversMissingSuccessFact() {
        PaymentDO pending = payment("CREATED");
        pending.setChannelCode("BALANCE");
        when(paymentMapper.selectAllByOrderId(ORDER_ID)).thenReturn(List.of(pending));
        when(userBalanceInternalClient.close(eq(USER_ID), eq(INTERNAL_SCOPE_TOKEN), any())).thenReturn(ApiResponse.success("PAID"));
        when(paymentMapper.markSuccessIfCreated(eq(PAYMENT_NO), any(), anyString())).thenReturn(1);
        when(paymentMapper.selectByPaymentNo(PAYMENT_NO)).thenReturn(payment("SUCCESS"));
        PaymentCloseResult closeResult = paymentService.closeUnpaidOrder(ORDER_ID);
        assertEquals("PAID", closeResult.status());
        assertEquals(LocalDateTime.of(2026, 11, 13, 9, 30), closeResult.paidAt());
        verify(paymentGate).beginClose(ORDER_ID);
        verify(paymentMapper, never()).closeIfCreated(anyString());
    }
}
