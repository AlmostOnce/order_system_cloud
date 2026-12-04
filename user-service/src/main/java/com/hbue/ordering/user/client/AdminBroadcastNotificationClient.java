package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.Map;

/**
 * 管理端群发站内信客户端。
 *
 * <p>与其它站内信写入一样走服务间共享密钥，网关不暴露通知服务的内部前缀。
 * 用户服务负责收件人解析与分片，通知服务负责幂等落库与在线提示。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@FeignClient(name = "notification-service", contextId = "adminBroadcastNotificationClient")
public interface AdminBroadcastNotificationClient {

    /**
     * 写入一批群发站内信。
     *
     * @param internalToken 服务间共享密钥
     * @param request       批次标识、收件人编号与正文
     * @return 本批投递统计
     */
    @PostMapping("/internal/notifications/broadcast")
    ApiResponse<Map<String, Object>> broadcast(
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestBody Map<String, Object> request
    );
}
