package com.hbue.ordering.ai.client;

import com.hbue.ordering.ai.client.dto.AiOrderPageView;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 订单服务只读客户端：按当前登录用户查询本人订单。
 *
 * <p>用于 AI 只读工具。请求原样透传当前用户的 {@code Authorization} 头，
 * 下游订单服务按令牌中的用户身份过滤数据，AI 侧不传用户 ID，模型也无法指定
 * 查询他人订单。</p>
 *
 * <p>本客户端只声明 GET 只读接口，不暴露下单、取消、退款等写操作。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@FeignClient(name = "order-service", contextId = "aiOrderReadClient")
public interface AiOrderReadClient {

    /**
     * 查询当前登录用户的订单摘要页。
     *
     * @param authorization 透传的用户 Bearer 令牌
     * @param status        状态筛选编码，固定传 {@code all}
     * @param cursor        游标，工具不使用，固定为 null
     * @param limit         返回条数上限，由工具限制在 1~5
     * @return 订单摘要页
     */
    @GetMapping("/orders/list")
    ApiResponse<AiOrderPageView> listMyOrders(@RequestHeader("Authorization") String authorization,
                                               @RequestParam("status") String status,
                                               @RequestParam(value = "cursor", required = false) String cursor,
                                               @RequestParam("limit") int limit);
}
