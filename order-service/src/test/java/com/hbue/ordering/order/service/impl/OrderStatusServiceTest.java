package com.hbue.ordering.order.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.coupon.api.client.CouponServiceClient;
import com.hbue.ordering.coupon.api.dto.CouponReleaseRequest;
import com.hbue.ordering.order.api.error.OrderErrorCode;
import com.hbue.ordering.order.enums.OrderStatus;
import com.hbue.ordering.order.mapper.OrderItemMapper;
import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;
import com.hbue.ordering.order.service.OrderPersistenceService;
import com.hbue.ordering.order.vo.OrderStatusVO;
import com.hbue.ordering.order.vo.PaymentCloseVO;
import com.hbue.ordering.product.api.client.ProductServiceClient;
import com.hbue.ordering.stock.api.client.StockServiceClient;
import com.hbue.ordering.stock.api.dto.StockRestoreRequest;
import com.hbue.ordering.user.api.client.UserServiceClient;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 订单状态业务服务测试。
 *
 * @author order-system
 * @date 2026-09-28
 */
@ExtendWith(MockitoExtension.class)
class OrderStatusServiceTest {

    private static final Long ORDER_ID = 701L;
    private static final Long CUSTOMER_ID = 37L;
    private static final Long OPERATOR_ID = 55L;
    private static final Long WINDOW_ID = 3L;

    @Mock
    private UserServiceClient userServiceClient;

    @Mock
    private ProductServiceClient productServiceClient;

    @Mock
    private OrderPersistenceService orderPersistenceService;

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderItemMapper orderItemMapper;

    @Mock
    private DataScopeService dataScopeService;

    @Mock
    private ManagementAuditLogger auditLogger;

    @Mock
    private StockServiceClient stockServiceClient;

    @Mock
    private CouponServiceClient couponServiceClient;

    @Mock
    private com.hbue.ordering.order.feign.PaymentCloseClient paymentClose;
    private OrderServiceImpl orderService;

    /**
     * 创建使用隔离依赖的订单业务服务。
     */
    @BeforeEach
    void setUp() {
        orderService = new OrderServiceImpl(
                userServiceClient,
                productServiceClient,
                orderPersistenceService,
                orderItemMapper,
                dataScopeService,
                auditLogger,
                stockServiceClient,
                couponServiceClient,
                "test-internal-token",
                mock(com.hbue.ordering.order.service.MerchantNotificationPublisher.class)
        );
        ReflectionTestUtils.setField(orderService, "baseMapper", orderMapper);
        orderService.setPaymentClose(paymentClose);
        org.mockito.Mockito.lenient().when(paymentClose.close(ORDER_ID, "test-internal-token"))
                .thenReturn(ApiResponse.success(new PaymentCloseVO("CLOSED", null)));
    }

    /**
     * 顾客只能取消自己的待支付订单。
     */
    @Test
    void shouldCancelOwnPendingPaymentOrder() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "待支付", 4)
        );
        when(orderPersistenceService.updateStatusIfUnchanged(
                ORDER_ID,
                "待支付",
                4,
                "已取消"
        )).thenReturn(true);
        OrderItemDO item = new OrderItemDO();
        item.setProductId(101L);
        item.setQuantity(2);
        when(orderItemMapper.selectByOrderId(ORDER_ID)).thenReturn(List.of(item));
        when(stockServiceClient.restore(eq("test-internal-token"), any()))
                .thenReturn(ApiResponse.success(null));

        OrderStatusVO result = orderService.cancelOrder(
                CUSTOMER_ID,
                ORDER_ID
        );

        assertEquals(ORDER_ID, result.getOrderId());
        assertEquals("已取消", result.getStatus());
        ArgumentCaptor<StockRestoreRequest> captor = ArgumentCaptor.forClass(StockRestoreRequest.class);
        verify(stockServiceClient).restore(eq("test-internal-token"), captor.capture());
        assertEquals("TEST-701", captor.getValue().getBizRef());
        assertEquals(WINDOW_ID, captor.getValue().getWindowId());
        assertEquals(CUSTOMER_ID, captor.getValue().getOperatorId());
        assertEquals(101L, captor.getValue().getItems().getFirst().getProductId());
        assertEquals(2, captor.getValue().getItems().getFirst().getQuantity());
        verify(orderPersistenceService).updateStatusIfUnchanged(
                ORDER_ID,
                "待支付",
                4,
                "已取消"
        );
    }

    /**
     * 订单状态与库存取消成功后，按订单号释放已锁定的券。
     */
    @Test
    void shouldReleaseLockedCouponAfterSuccessfulCancellationAndStockRestore() {
        OrderDO order = order(CUSTOMER_ID, "待支付", 4);
        order.setUserCouponId(710L);
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order);
        when(orderPersistenceService.updateStatusIfUnchanged(ORDER_ID, "待支付", 4, "已取消"))
                .thenReturn(true);
        OrderItemDO item = new OrderItemDO();
        item.setProductId(101L);
        item.setQuantity(1);
        when(orderItemMapper.selectByOrderId(ORDER_ID)).thenReturn(List.of(item));
        when(stockServiceClient.restore(eq("test-internal-token"), any()))
                .thenReturn(ApiResponse.success(null));
        when(couponServiceClient.release(eq("test-internal-token"), any(CouponReleaseRequest.class)))
                .thenReturn(ApiResponse.success(null));

        assertEquals("已取消", orderService.cancelOrder(CUSTOMER_ID, ORDER_ID).getStatus());

        ArgumentCaptor<CouponReleaseRequest> request = ArgumentCaptor.forClass(CouponReleaseRequest.class);
        verify(couponServiceClient).release(eq("test-internal-token"), request.capture());
        assertEquals("TEST-701", request.getValue().getOrderNo());
    }

    /**
     * 支付仍待确认时不能取消订单或释放已锁定优惠券。
     */
    @Test
    void shouldNotReleaseCouponWhenPaymentCloseResultIsUnknown() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(paymentClose.close(ORDER_ID, "test-internal-token"))
                .thenReturn(ApiResponse.success(new PaymentCloseVO("UNKNOWN", null)));

        assertThrows(BusinessException.class, () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID));

        verify(couponServiceClient, never()).release(any(), any());
        verify(stockServiceClient, never()).restore(any(), any());
    }

    /**
     * 关单与支付成功竞争时以真实 paidAt 推进订单，不回补库存或释放锁券。
     */
    @Test
    void shouldNotReleaseCouponWhenPaymentCloseConfirmsPaid() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(paymentClose.close(ORDER_ID, "test-internal-token"))
                .thenReturn(ApiResponse.success(new PaymentCloseVO("PAID", LocalDateTime.of(2026, 11, 17, 10, 30))));
        when(orderPersistenceService.markPaidIfUnchanged(ORDER_ID, 4, LocalDateTime.of(2026, 11, 17, 10, 30)))
                .thenReturn(true);

        assertEquals("已支付", orderService.cancelOrder(CUSTOMER_ID, ORDER_ID).getStatus());

        verify(couponServiceClient, never()).release(any(), any());
        verify(stockServiceClient, never()).restore(any(), any());
    }

    /**
     * 库存不可用时抛出异常，交给全局事务回滚取消状态。
     */
    @Test
    void shouldFailCancellationWhenStockRestoreUnavailable() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(orderPersistenceService.updateStatusIfUnchanged(ORDER_ID, "待支付", 4, "已取消"))
                .thenReturn(true);
        OrderItemDO item = new OrderItemDO();
        item.setProductId(101L);
        item.setQuantity(2);
        when(orderItemMapper.selectByOrderId(ORDER_ID)).thenReturn(List.of(item));
        when(stockServiceClient.restore(eq("test-internal-token"), any()))
                .thenReturn(ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "库存服务暂时不可用"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID));

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), exception.getErrorCode().code());
    }

    /**
     * 关单已确认返回 CLOSED，但后续回补库存失败时订单会回滚为待支付；
     * 支付库的关闭标记不随全局事务回滚，必须补偿撤销，否则用户再也无法支付该订单。
     */
    @Test
    void shouldReopenPaymentGateWhenCancellationRollsBackAfterClose() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(orderPersistenceService.updateStatusIfUnchanged(ORDER_ID, "待支付", 4, "已取消"))
                .thenReturn(true);
        OrderItemDO item = new OrderItemDO();
        item.setProductId(101L);
        item.setQuantity(2);
        when(orderItemMapper.selectByOrderId(ORDER_ID)).thenReturn(List.of(item));
        when(stockServiceClient.restore(eq("test-internal-token"), any()))
                .thenReturn(ApiResponse.failure(CommonErrorCode.SERVICE_UNAVAILABLE, "库存服务暂时不可用"));

        assertThrows(BusinessException.class, () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID));

        verify(paymentClose).reopen(ORDER_ID, "test-internal-token");
    }

    /**
     * 关单调用本身抛错时订单取消不成立，同样要撤销可能已经置位的关闭标记。
     */
    @Test
    void shouldReopenPaymentGateWhenCloseCallThrows() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(paymentClose.close(ORDER_ID, "test-internal-token"))
                .thenThrow(new IllegalStateException("payments unavailable"));

        assertThrows(IllegalStateException.class, () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID));

        verify(paymentClose).reopen(ORDER_ID, "test-internal-token");
    }

    /**
     * 关单确认支付已成功时不能撤销关闭标记，否则晚到回调可能在已支付订单上再次记账。
     */
    @Test
    void shouldNotReopenPaymentGateWhenPaymentAlreadySucceeded() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(paymentClose.close(ORDER_ID, "test-internal-token"))
                .thenReturn(ApiResponse.success(new PaymentCloseVO("PAID", LocalDateTime.of(2026, 11, 17, 10, 30))));
        when(orderPersistenceService.markPaidIfUnchanged(ORDER_ID, 4, LocalDateTime.of(2026, 11, 17, 10, 30)))
                .thenReturn(true);

        assertEquals("已支付", orderService.cancelOrder(CUSTOMER_ID, ORDER_ID).getStatus());

        verify(paymentClose, never()).reopen(any(), any());
    }

    @Test
    void shouldNotRestoreStockAgainWhenAlreadyCancelled() {        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "已取消", 5));
        assertEquals("已取消", orderService.cancelOrder(CUSTOMER_ID, ORDER_ID).getStatus());
        verify(stockServiceClient, never()).restore(any(), any());
    }

    @Test
    void shouldFailWhenCancellationHasNoOrderItems() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(order(CUSTOMER_ID, "待支付", 4));
        when(orderPersistenceService.updateStatusIfUnchanged(ORDER_ID, "待支付", 4, "已取消"))
                .thenReturn(true);
        when(orderItemMapper.selectByOrderId(ORDER_ID)).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID));
        verify(stockServiceClient, never()).restore(any(), any());
    }

    @Test
    void shouldRunCancellationInGlobalTransaction() throws NoSuchMethodException {
        GlobalTransactional transaction = OrderServiceImpl.class
                .getMethod("cancelOrder", Long.class, Long.class).getAnnotation(GlobalTransactional.class);
        assertNotNull(transaction);
        assertEquals(Exception.class, transaction.rollbackFor()[0]);
    }

    @Test
    void shouldReturnNotFoundWhenCancellingMissingOrder() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(null);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID)
        );

        assertEquals(OrderErrorCode.ORDER_NOT_FOUND.code(),
                exception.getErrorCode().code());
        verify(orderPersistenceService, never())
                .updateStatusIfUnchanged(ORDER_ID, "待支付", 0, "已取消");
    }

    /**
     * 不属于当前顾客的订单按不存在处理，避免泄露订单信息。
     */
    @Test
    void shouldHideAnotherCustomersOrderWhenCancelling() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(88L, "待支付", 2)
        );

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID)
        );

        assertEquals(OrderErrorCode.ORDER_NOT_FOUND.code(),
                exception.getErrorCode().code());
        verify(orderPersistenceService, never())
                .updateStatusIfUnchanged(ORDER_ID, "待支付", 2, "已取消");
    }

    /**
     * 已支付订单不能通过顾客取消接口直接取消。
     */
    @Test
    void shouldRejectCancellingPaidOrder() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "已支付", 5)
        );

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID)
        );

        assertEquals(OrderErrorCode.ORDER_NOT_CANCELLABLE.code(),
                exception.getErrorCode().code());
        verify(orderPersistenceService, never())
                .updateStatusIfUnchanged(ORDER_ID, "已支付", 5, "已取消");
    }

    /**
     * 商家可以将范围内的已支付订单推进到制作中。
     */
    @Test
    void shouldAdvancePaidOrderToPreparing() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "已支付", 6)
        );
        when(dataScopeService.canAccessWindow(OPERATOR_ID, WINDOW_ID))
                .thenReturn(true);
        when(orderPersistenceService.updateStatusIfUnchanged(
                ORDER_ID,
                "已支付",
                6,
                "制作中"
        )).thenReturn(true);

        OrderStatusVO result = orderService.advanceOrderStatus(
                OPERATOR_ID,
                ORDER_ID,
                OrderStatus.PREPARING
        );

        assertEquals("制作中", result.getStatus());
        verify(orderPersistenceService).updateStatusIfUnchanged(
                ORDER_ID,
                "已支付",
                6,
                "制作中"
        );
    }

    /**
     * 订单不落在操作者范围内时按订单不存在处理，避免探测订单是否存在。
     */
    @Test
    void shouldHideOutOfScopeOrderWhenAdvancing() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "已支付", 6)
        );
        when(dataScopeService.canAccessWindow(OPERATOR_ID, WINDOW_ID))
                .thenReturn(false);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.advanceOrderStatus(
                        OPERATOR_ID,
                        ORDER_ID,
                        OrderStatus.PREPARING
                )
        );

        assertEquals(OrderErrorCode.ORDER_NOT_FOUND.code(),
                exception.getErrorCode().code());
        verify(orderPersistenceService, never())
                .updateStatusIfUnchanged(ORDER_ID, "已支付", 6, "制作中");
    }

    /**
     * 商家不能跳过履约步骤或手动伪造支付成功。
     */
    @Test
    void shouldRejectSkippedAndPaymentStatusTransitionsByManager() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "已支付", 6)
        );
        when(dataScopeService.canAccessWindow(OPERATOR_ID, WINDOW_ID))
                .thenReturn(true);

        BusinessException skippedTransition = assertThrows(
                BusinessException.class,
                () -> orderService.advanceOrderStatus(
                        OPERATOR_ID,
                        ORDER_ID,
                        OrderStatus.COMPLETED
                )
        );
        BusinessException fakePayment = assertThrows(
                BusinessException.class,
                () -> orderService.advanceOrderStatus(
                        OPERATOR_ID,
                        ORDER_ID,
                        OrderStatus.PAID
                )
        );

        assertEquals(OrderErrorCode.ORDER_STATUS_CHANGED.code(),
                skippedTransition.getErrorCode().code());
        assertEquals(OrderErrorCode.ORDER_STATUS_CHANGED.code(),
                fakePayment.getErrorCode().code());
        verify(orderPersistenceService, never())
                .updateStatusIfUnchanged(ORDER_ID, "已支付", 6, "已完成");
    }

    /**
     * 商家请求缺少目标状态时必须在查询订单前返回参数错误。
     */
    @Test
    void shouldRejectMissingManagerTargetStatus() {
        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.advanceOrderStatus(
                        OPERATOR_ID,
                        ORDER_ID,
                        null
                )
        );

        assertEquals(CommonErrorCode.BAD_REQUEST.code(),
                exception.getErrorCode().code());
        verify(orderMapper, never()).selectById(ORDER_ID);
    }

    /**
     * 数据库中出现未登记状态时应按服务端数据异常处理。
     */
    @Test
    void shouldRejectUnknownStoredOrderStatus() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "未知状态", 1)
        );

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID)
        );

        assertEquals(CommonErrorCode.INTERNAL_ERROR.code(),
                exception.getErrorCode().code());
        verify(orderPersistenceService, never())
                .updateStatusIfUnchanged(ORDER_ID, "未知状态", 1, "已取消");
    }

    /**
     * 并发状态更新中落后的请求返回冲突，不覆盖先完成的迁移。
     */
    @Test
    void shouldReturnConflictWhenOptimisticStatusUpdateLosesRace() {
        when(orderMapper.selectById(ORDER_ID)).thenReturn(
                order(CUSTOMER_ID, "待支付", 7)
        );
        when(orderPersistenceService.updateStatusIfUnchanged(
                ORDER_ID,
                "待支付",
                7,
                "已取消"
        )).thenReturn(false);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> orderService.cancelOrder(CUSTOMER_ID, ORDER_ID)
        );

        assertEquals(OrderErrorCode.ORDER_STATUS_CHANGED.code(),
                exception.getErrorCode().code());
        verify(stockServiceClient, never()).restore(any(), any());
    }

    /**
     * 构造订单状态业务测试数据。
     *
     * @param userId  订单所属顾客 ID
     * @param status  当前状态
     * @param version 乐观锁版本号
     * @return 订单持久化对象
     */
    private OrderDO order(Long userId, String status, Integer version) {
        OrderDO orderDO = new OrderDO();
        orderDO.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 4, 12, 0));
        orderDO.setOrderId(ORDER_ID);
        orderDO.setOrderNo("TEST-701");
        orderDO.setUserId(userId);
        orderDO.setWindowId(WINDOW_ID);
        orderDO.setStatus(status);
        orderDO.setVersion(version);
        return orderDO;
    }

    @Test
    void automaticExpiryUsesSystemOperatorAndExistingRestoreProtocol() {
        var expired = order(CUSTOMER_ID, "待支付", 4);
        expired.setExpiresAt(java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).minusSeconds(1));
        when(orderMapper.selectById(ORDER_ID)).thenReturn(expired);
        when(orderPersistenceService.updateStatusIfUnchanged(ORDER_ID, "待支付", 4, "已取消")).thenReturn(true);
        var item = new OrderItemDO();
        item.setProductId(101L);
        item.setQuantity(2);
        when(orderItemMapper.selectByOrderId(ORDER_ID)).thenReturn(List.of(item));
        when(stockServiceClient.restore(eq("test-internal-token"), any())).thenReturn(ApiResponse.success(null));
        assertEquals("已取消", orderService.cancelExpiredOrder(ORDER_ID).getStatus());
        var request = ArgumentCaptor.forClass(StockRestoreRequest.class);
        verify(stockServiceClient).restore(eq("test-internal-token"), request.capture());
        org.junit.jupiter.api.Assertions.assertNull(request.getValue().getOperatorId());
        assertEquals("订单十五分钟未支付自动取消", request.getValue().getRemark());
    }
}
