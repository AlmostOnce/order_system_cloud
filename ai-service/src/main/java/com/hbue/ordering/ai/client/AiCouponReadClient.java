package com.hbue.ordering.ai.client;

import com.hbue.ordering.ai.client.dto.AiUserCouponView;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * 优惠券服务只读客户端：按当前登录用户查询本人持有的优惠券。
 *
 * <p>用于 AI 只读工具。请求透传当前用户的 {@code Authorization} 头，
 * 由优惠券服务按令牌身份返回持券；AI 侧不传用户 ID，也不暴露领券、核销等写操作。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@FeignClient(name = "coupon-service", contextId = "aiCouponReadClient")
public interface AiCouponReadClient {

    /**
     * 查询当前登录用户持有的优惠券列表。
     *
     * @param authorization 透传的用户 Bearer 令牌
     * @return 用户持券列表
     */
    @GetMapping("/coupons/mine")
    ApiResponse<List<AiUserCouponView>> listMyCoupons(@RequestHeader("Authorization") String authorization);
}
