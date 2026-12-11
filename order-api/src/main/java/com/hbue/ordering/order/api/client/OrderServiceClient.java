package com.hbue.ordering.order.api.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.api.client.fallback.OrderServiceClientFallbackFactory;
import com.hbue.ordering.order.api.vo.OrderCartSnapshotVO;
import com.hbue.ordering.order.api.vo.OrderReorderSnapshotVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 订单详情远程读取契约，通过 Nacos 服务名调用，不绕过订单归属校验。
 * 调用方必须透传当前用户的 Bearer Token，不使用伪造用户 ID 的内部请求。
 */
@FeignClient(name = "order-service", contextId = "cartOrderServiceClient",
        fallbackFactory = OrderServiceClientFallbackFactory.class)
public interface OrderServiceClient {
    /**
     * 读取当前用户自己订单的购买事实；不存在或越权由服务端统一返回 404。
     *
     * @param orderId 已创建的订单 ID
     * @return 订单详情中用于清理的字段
     */
    @GetMapping("/orders/{orderId}")
    ApiResponse<OrderCartSnapshotVO> getOrder(@PathVariable("orderId") Long orderId);

    /**
     * 读取当前用户自己订单的购买明细，供"再来一单"还原购物车条目。
     *
     * <p>与 {@link #getOrder(Long)} 命中同一个详情接口，只是投影更宽（多出状态、快照单价与菜品名称），
     * 因为再来一单需要：状态决定能否执行、快照单价用于提示价格变动、名称用于失败项展示。
     * 两者共用同一份令牌与同一道归属校验，不新增任何内部信任通道。</p>
     *
     * <p>订单不存在、不属于当前用户、或订单服务不可用时，都返回失败响应；
     * 调用方必须按失败处理，不得退化成"空订单也能继续"。</p>
     *
     * @param orderId 当前用户自己的订单 ID
     * @return 订单归属窗口、状态与购买明细快照
     */
    @GetMapping("/orders/{orderId}")
    ApiResponse<OrderReorderSnapshotVO> getOrderForReorder(@PathVariable("orderId") Long orderId);

    /**
     * 服务端发起的购物车回灌专用：按订单主键读取购买明细快照。
     *
     * <p>与 {@link #getOrderForReorder(Long)} 的关键区别是调用身份：再来一单是学生在前端点击，
     * 可以用他的 Bearer Token 走归属校验；超时回灌发生在关单之后，没有学生会话，
     * 只能用服务间共享令牌读取订单服务自己的数据。响应字段与再来一单完全一致，
     * 避免购物车里出现第二套还原规则。</p>
     *
     * @param orderId 已取消的订单 ID
     * @param token   服务间共享内部令牌
     * @return 订单窗口、状态与购买明细快照
     */
    @GetMapping("/internal/orders/{orderId}/cart-snapshot")
    ApiResponse<OrderReorderSnapshotVO> getCartSnapshotForRestore(
            @PathVariable("orderId") Long orderId,
            @RequestHeader("X-Internal-Token") String token
    );
}
