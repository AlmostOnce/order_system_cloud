package com.hbue.ordering.notification.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.notification.dto.NotificationPreferenceUpdateRequest;
import com.hbue.ordering.notification.service.NotificationPreferenceService;
import com.hbue.ordering.notification.service.NotificationService;
import com.hbue.ordering.notification.vo.NotificationConversationVO;
import com.hbue.ordering.notification.vo.NotificationPageVO;
import com.hbue.ordering.notification.vo.NotificationPreferenceVO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;

/**
 * 本人系统通知HTTP接口。查询、标记已读和通知偏好均使用JWT解析后的用户编号，不接受接收人参数。
 */
@RestController
@RequestMapping("/notifications")
public class NotificationController {
    /** 实际会收到商家待办的角色；只有这些角色需要看到 MERCHANT 开关。 */
    private static final Set<String> MERCHANT_ROLES = Set.of("STALL_MANAGER", "RESTAURANT_MANAGER");

    /** 商家待办偏好分类编码，与 NotificationCategory.MERCHANT 保持一致。 */
    private static final String MERCHANT_CATEGORY = "MERCHANT";

    private final NotificationService service;

    /**
     * 通知偏好业务接口，与通知查询共用当前认证用户范围。
     */
    private final NotificationPreferenceService preferences;

    /**
     * 注入本人通知与通知偏好业务接口；认证后的内部用户编号由JWT解析结果提供。
     */
    public NotificationController(NotificationService service, NotificationPreferenceService preferences) {
        this.service = service;
        this.preferences = preferences;
    }

    /**
     * 按当前用户可访问范围查询游标页。游标属于其他用户时拒绝；额外取一条判断下一页，避免加载全部记录。
     */
    @GetMapping
    public ApiResponse<NotificationPageVO> page(@AuthenticationPrincipal Jwt jwt,
                                                @RequestParam(name = "cursor", required = false) String cursor, @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return ApiResponse.success(service.page(Long.parseLong(jwt.getSubject()), cursor, limit));
    }

    /**
     * 返回当前认证用户尚未阅读的系统订单通知数量，与商家聊天未读保持独立。
     */
    @GetMapping("/unread-count")
    public ApiResponse<Long> unread(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(service.unreadCount(Long.parseLong(jwt.getSubject())));
    }

    /**
     * 查询当前用户的系统通知会话。
     *
     * <p>会话是消息页的一等对象：是否存在由服务端根据历史通知决定，客户端不再
     * 硬编码「订单中心」空会话；未读数与红点使用同一统计口径。</p>
     */
    @GetMapping("/conversations")
    public ApiResponse<List<NotificationConversationVO>> conversations(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(service.conversations(Long.parseLong(jwt.getSubject())));
    }

    /**
     * 确认通知属于本人后标记已读；不存在与他人通知统一拒绝，不让客户端指定接收人。
     */
    @PostMapping("/{notificationId}/read")
    public ApiResponse<Void> markRead(@AuthenticationPrincipal Jwt jwt, @PathVariable("notificationId") String id) {
        service.markRead(Long.parseLong(jwt.getSubject()), id);
        return ApiResponse.success(null);
    }

    /**
     * 只更新当前认证用户的全部系统通知，不改变商家聊天的独立阅读水位。
     */
    @PostMapping("/read-all")
    public ApiResponse<Void> markAllRead(@AuthenticationPrincipal Jwt jwt) {
        service.markAllRead(Long.parseLong(jwt.getSubject()));
        return ApiResponse.success(null);
    }

    /**
     * 查询当前用户的通知分类开关。
     *
     * <p>未保存过的分类按默认开启返回，客户端可直接渲染设置页；
     * 该接口只读取本人设置，用户编号来自JWT。</p>
     */
    @GetMapping("/preferences")
    public ApiResponse<List<NotificationPreferenceVO>> preferences(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(visiblePreferences(jwt, preferences.list(Long.parseLong(jwt.getSubject()))));
    }

    /**
     * 修改当前用户的通知分类开关。
     *
     * <p>请求只描述要修改的分类，服务端校验分类编码与开关状态后在同一事务内保存，
     * 并返回保存后的完整列表，客户端不需要再次查询。</p>
     */
    @PutMapping("/preferences")
    public ApiResponse<List<NotificationPreferenceVO>> updatePreferences(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody NotificationPreferenceUpdateRequest body
    ) {
        return ApiResponse.success(visiblePreferences(
                jwt, preferences.update(Long.parseLong(jwt.getSubject()), body)));
    }

    /**
     * 过滤当前角色看不到的分类。
     *
     * <p>MERCHANT 只对店主与餐厅经理有意义；学生、总经理和系统管理员既不会收到
     * 这类站内信，也不应在设置页看到一个永远没有内容的开关。服务端统一过滤，
     * 避免只靠某一个客户端隐藏而其他客户端仍展示。</p>
     */
    private List<NotificationPreferenceVO> visiblePreferences(
            Jwt jwt, List<NotificationPreferenceVO> items) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        boolean merchant = roles != null && roles.stream().anyMatch(MERCHANT_ROLES::contains);
        if (merchant) return items;
        return items.stream()
                .filter(item -> !MERCHANT_CATEGORY.equals(item.category()))
                .toList();
    }
}
