package com.hbue.ordering.ai.client;

import com.hbue.ordering.ai.client.dto.AiCartView;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * 购物车服务只读客户端：按当前登录用户查询本人购物车。
 *
 * <p>用于 AI 只读工具。请求透传当前用户的 {@code Authorization} 头，
 * 由购物车服务按令牌身份返回数据；AI 侧不传用户 ID。</p>
 *
 * <p>本客户端只声明 GET 只读接口，不暴露加购、改数量、结算等写操作。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@FeignClient(name = "cart-service", contextId = "aiCartReadClient")
public interface AiCartReadClient {

    /**
     * 查询当前登录用户的购物车。
     *
     * @param authorization 透传的用户 Bearer 令牌
     * @return 购物车汇总
     */
    @GetMapping("/cart")
    ApiResponse<AiCartView> getMyCart(@RequestHeader("Authorization") String authorization);
}
