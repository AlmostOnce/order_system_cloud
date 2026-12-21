package com.hbue.ordering.ai.client;

import com.hbue.ordering.ai.client.dto.AiWindowView;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * 商品服务只读客户端：查询当前营业窗口列表。
 *
 * <p>用于 AI 只读工具。窗口摘要接口在商品服务侧同样要求认证，因此请求需透传
 * 当前用户的 {@code Authorization} 头；返回数据是公开的窗口营业信息，不涉及
 * 他人隐私。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@FeignClient(name = "product-service", contextId = "aiProductReadClient")
public interface AiProductReadClient {

    /**
     * 查询窗口摘要列表。
     *
     * @param authorization 透传的用户 Bearer 令牌
     * @return 窗口摘要列表，包含营业标记
     */
    @GetMapping("/products/windows")
    ApiResponse<List<AiWindowView>> listWindows(@RequestHeader("Authorization") String authorization);
}
