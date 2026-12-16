package com.hbue.ordering.order.feign;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.vo.CartRestoreVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 购物车服务内部接口：订单超时取消后回灌购物车。
 *
 * <p>只在关单提交成功之后调用。回灌是补偿动作，调用失败不能影响已经成立的取消结果，
 * 因此调用方必须自行捕获异常并记录日志，不能让它冒泡回滚关单事务。</p>
 *
 * <p>接口幂等：目标窗口购物车非空时不做写入，重复调用返回相同结果，
 * 因此 MQ 链路与兜底扫描同时触发同一订单也不会重复回灌。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@FeignClient(name = "cart-service", contextId = "orderCartRestore")
public interface CartRestoreClient {

    /**
     * 把已取消订单的菜品回灌到该用户对应窗口的购物车。
     *
     * @param userId  订单所属用户 ID
     * @param orderId 已取消的订单 ID
     * @param token   服务间共享内部令牌
     * @return 回灌结果
     */
    @PostMapping("/internal/carts/{userId}/orders/{orderId}/restore")
    ApiResponse<CartRestoreVO> restore(@PathVariable("userId") Long userId,
                                       @PathVariable("orderId") Long orderId,
                                       @RequestHeader("X-Internal-Token") String token);
}
