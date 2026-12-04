package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.dto.request.AdminBroadcastRequest;
import com.hbue.ordering.user.service.AdminNotificationBroadcastService;
import com.hbue.ordering.user.vo.AdminBroadcastResultVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统管理员群发站内信入口。
 *
 * <p>角色门禁与收件人解析都放在用户服务，通知服务只按内部编号落库。接口写审计留痕，
 * 但不把通知正文放进审计快照：正文可能包含运营信息，日志里只记录动作与目标类型。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Validated
@RestController
@Tag(name = "管理端群发通知")
@RequestMapping("/users/admin/notifications")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class AdminNotificationBroadcastController {

    /** 群发业务服务。 */
    private final AdminNotificationBroadcastService broadcastService;

    /**
     * 创建群发通知控制器。
     *
     * @param broadcastService 群发业务服务
     */
    public AdminNotificationBroadcastController(AdminNotificationBroadcastService broadcastService) {
        this.broadcastService = broadcastService;
    }

    /**
     * 向指定角色或指定账号群发站内信。
     *
     * @param request 批次、收件人范围与正文
     * @return 收件人数与投递统计
     */
    @PostMapping("/broadcast")
    @Audited(action = "NOTIFICATION_BROADCAST", targetType = "NOTIFICATION_BROADCAST", snapshot = false)
    public ApiResponse<AdminBroadcastResultVO> broadcast(@Valid @RequestBody AdminBroadcastRequest request) {
        return ApiResponse.success(broadcastService.broadcast(request));
    }
}
