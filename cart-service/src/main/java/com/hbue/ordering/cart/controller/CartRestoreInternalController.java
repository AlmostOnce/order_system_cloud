package com.hbue.ordering.cart.controller;

import com.hbue.ordering.cart.service.CartReorderService;
import com.hbue.ordering.cart.vo.CartRestoreResultVO;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 购物车内部接口：订单超时关单后的菜品回灌。
 *
 * <p>为什么必须放在内部接口而不是让学生端再调一次「再来一单」：关单可能由 MQ 延迟消息或
 * 数据库兜底扫描触发，那时没有学生会话，也不该依赖学生当时是否打开着应用。
 * 回灌是关单的补偿动作，由服务端自己完成。</p>
 *
 * <p>身份不来自 JWT 而来自路径中的 {@code userId}，因此必须用服务间共享令牌校验，
 * 否则任何人都能构造请求把别人订单的菜写进别人购物车。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@RestController
@RequestMapping("/internal/carts")
public class CartRestoreInternalController {

    /**
     * 回灌复用再来一单的快照替换能力，不另写一套购物车写入逻辑。
     */
    private final CartReorderService reorderService;

    /**
     * 服务间共享令牌校验器。
     */
    private final InternalScopeTokenVerifier internalScopeTokenVerifier;

    /**
     * 创建内部接口。
     *
     * @param reorderService             再来一单与回灌服务
     * @param internalScopeTokenVerifier 内部调用令牌校验器
     */
    public CartRestoreInternalController(CartReorderService reorderService,
                                         InternalScopeTokenVerifier internalScopeTokenVerifier) {
        this.reorderService = reorderService;
        this.internalScopeTokenVerifier = internalScopeTokenVerifier;
    }

    /**
     * 把已取消订单的菜品回灌到该用户对应窗口的购物车。
     *
     * <p>接口本身幂等：购物车非空时不做任何写入，重复调用返回相同结果。</p>
     *
     * @param userId  订单所属用户 ID
     * @param orderId 已取消的订单 ID
     * @param token   服务间共享内部令牌
     * @return 回灌结果，包含是否写入与跳过原因
     */
    @PostMapping("/{userId}/orders/{orderId}/restore")
    public ApiResponse<CartRestoreResultVO> restore(
            @PathVariable("userId") Long userId,
            @PathVariable("orderId") Long orderId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        internalScopeTokenVerifier.verify(token);
        return ApiResponse.success(reorderService.restoreAfterCancel(userId, orderId));
    }
}
