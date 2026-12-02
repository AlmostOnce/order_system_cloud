package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.Map;

/**
 * 通知服务违规警告客户端（违规处置方案 §3.2/§3.3）。
 *
 * <p>只承载处罚升级制的首违警告：用户服务负责判定量刑，通知服务负责落库、
 * 偏好判断与在线提示。调用是**尽力而为**的——失败只记日志，不回滚处罚、
 * 不回滚前科记录，由 {@code UserServiceImpl} 侧的 try-catch 保证。</p>
 *
 * <p>该路径不在网关暴露，必须携带服务间共享密钥 {@code X-Internal-Token}。
 * 使用独立的 contextId，避免与其它客户端共用 Feign 配置。</p>
 *
 * @author order-system
 * @date 2026-12-02
 */
@FeignClient(name = "notification-service", contextId = "violationWarningClient")
public interface ViolationWarningClient {

    /**
     * 写入并推送违规警告站内信。
     *
     * <p>请求体用 Map 承载（recipientId/eventId/title/content），避免为一次性
     * 调用在 user-service 引入独立的请求 DTO；字段与通知服务
     * {@code ViolationWarningNotificationRequest} record 一致，由 Jackson 按名匹配。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       幂等事件与正文
     * @return 通知服务处理结果
     */
    @PostMapping("/internal/notifications/violation-warning")
    ApiResponse<Void> sendViolationWarning(
            @RequestHeader("X-Internal-Token") String internalToken,
            @RequestBody Map<String, Object> request
    );
}
