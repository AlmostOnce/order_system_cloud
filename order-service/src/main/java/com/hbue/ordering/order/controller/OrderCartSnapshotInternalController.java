package com.hbue.ordering.order.controller;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.order.api.vo.OrderReorderItem;
import com.hbue.ordering.order.api.vo.OrderReorderSnapshotVO;
import com.hbue.ordering.order.api.error.OrderErrorCode;
import com.hbue.ordering.order.mapper.OrderItemMapper;
import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * 订单服务的购物车回灌内部接口。
 *
 * <p>服务于"超时关单后把菜品放回购物车"这一补偿动作。该动作由服务端在关单提交后发起，
 * 没有学生会话，因此不能复用 {@code GET /orders/{id}} 那条依赖 Bearer Token 与归属校验的链路。
 * 这里改用服务间共享令牌，并且只暴露回灌需要的字段（窗口、状态、购买明细快照）。</p>
 *
 * <p>接口只读：不修改订单状态，不触发库存或优惠券补偿，那些动作仍由
 * {@code cancelExpiredOrder} 的全局事务负责。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@RestController
@RequestMapping("/internal/orders")
public class OrderCartSnapshotInternalController {

    /**
     * 订单主表查询。
     */
    private final OrderMapper orders;

    /**
     * 订单明细查询。
     */
    private final OrderItemMapper items;

    /**
     * 服务间共享令牌校验器。
     */
    private final InternalScopeTokenVerifier internalScopeTokenVerifier;

    /**
     * 创建内部快照接口。
     *
     * @param orders                    订单主表查询
     * @param items                     订单明细查询
     * @param internalScopeTokenVerifier 内部调用令牌校验器
     */
    public OrderCartSnapshotInternalController(OrderMapper orders, OrderItemMapper items,
                                               InternalScopeTokenVerifier internalScopeTokenVerifier) {
        this.orders = orders;
        this.items = items;
        this.internalScopeTokenVerifier = internalScopeTokenVerifier;
    }

    /**
     * 读取指定订单的购物车回灌快照。
     *
     * @param orderId 订单主键
     * @param token   服务间共享内部令牌
     * @return 窗口、状态与明细快照
     */
    @GetMapping("/{orderId}/cart-snapshot")
    public ApiResponse<OrderReorderSnapshotVO> cartSnapshot(
            @PathVariable("orderId") Long orderId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token
    ) {
        internalScopeTokenVerifier.verify(token);
        OrderDO order = orders.selectById(orderId);
        if (order == null) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        List<OrderItemDO> rows = items.selectByOrderId(orderId);
        List<OrderReorderItem> projected = new ArrayList<>();
        if (rows != null) {
            for (OrderItemDO row : rows) {
                projected.add(new OrderReorderItem(
                        row.getProductId(),
                        row.getQuantity(),
                        row.getSelectionKeySnapshot(),
                        row.getUnitPriceSnapshot(),
                        row.getProductNameSnapshot()
                ));
            }
        }
        return ApiResponse.success(new OrderReorderSnapshotVO(
                order.getOrderId(), order.getWindowId(), order.getStatus(), projected
        ));
    }
}
