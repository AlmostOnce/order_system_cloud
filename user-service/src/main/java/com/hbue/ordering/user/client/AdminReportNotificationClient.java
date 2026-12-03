package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.Map;

/**
 * 举报通知客户端：把每次有效举报写成一条管理员站内信。
 *
 * <p>与违规警告共用服务间共享密钥；事件标识取举报记录 ID，同一条举报重试不会重复发送消息。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@FeignClient(name = "notification-service", contextId = "adminReportNotificationClient")
public interface AdminReportNotificationClient {

    /**
     * 写入并推送举报通知。
     *
     * @param internalToken 服务间共享密钥
     * @param request       接收人、事件标识、对象与类型、累计次数
     * @return 通知服务处理结果
     */
    @PostMapping("/internal/notifications/admin-report")
    ApiResponse<Void> sendAdminReport(
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestBody Map<String, Object> request
    );
}
