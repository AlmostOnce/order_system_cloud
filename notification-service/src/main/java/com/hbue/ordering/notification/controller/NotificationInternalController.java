package com.hbue.ordering.notification.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.notification.dto.AdminReportNotificationRequest;
import com.hbue.ordering.notification.dto.BroadcastNotificationRequest;
import com.hbue.ordering.notification.dto.CouponExpiryNotificationRequest;
import com.hbue.ordering.notification.dto.MerchantNotificationRequest;
import com.hbue.ordering.notification.dto.ReviewDiscussionNotificationRequest;
import com.hbue.ordering.notification.dto.SupportReplyNotificationRequest;
import com.hbue.ordering.notification.dto.SupportStatusNotificationRequest;
import com.hbue.ordering.notification.dto.ViolationWarningNotificationRequest;
import com.hbue.ordering.notification.service.impl.AdminBroadcastNotificationService;
import com.hbue.ordering.notification.service.impl.MerchantNotificationService;
import com.hbue.ordering.notification.service.impl.AdminReportNotificationService;
import com.hbue.ordering.notification.service.impl.CouponExpiryNotificationService;
import com.hbue.ordering.notification.service.impl.ReviewDiscussionNotificationService;
import com.hbue.ordering.notification.service.impl.SupportNotificationService;
import com.hbue.ordering.notification.service.impl.ViolationNotificationService;
import com.hbue.ordering.notification.vo.BroadcastNotificationResultVO;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知服务内部接口。
 *
 * <p>仅允许服务之间通过共享密钥调用，网关不配置 {@code /internal/**} 路由。
 * 安全过滤链对该前缀匿名放行，由本控制器逐个校验 {@code X-Internal-Token}，
 * 校验失败统一返回 401。</p>
 *
 * @author order-system
 * @date 2026-11-23
 */
@RestController
@RequestMapping("/internal/notifications")
public class NotificationInternalController {

    /**
     * 支持回复通知业务服务。
     */
    private final SupportNotificationService supportNotificationService;

    /**
     * 服务间共享密钥校验器。
     */
    private final InternalScopeTokenVerifier internalScopeTokenVerifier;

    /**
     * 优惠券到期提醒业务服务。
     */
    private final CouponExpiryNotificationService couponExpiryNotificationService;

    /**
     * 评价评论提醒业务服务。
     */
    private final ReviewDiscussionNotificationService reviewDiscussionNotificationService;

    /**
     * 平台治理警告通知业务服务。
     */
    private final ViolationNotificationService violationNotificationService;

    /**
     * 举报受理通知业务服务。
     */
    private final AdminReportNotificationService adminReportNotificationService;

    /**
     * 管理员群发站内信业务服务。
     */
    private final AdminBroadcastNotificationService adminBroadcastNotificationService;

    /**
     * 商家待办通知业务服务。
     */
    private final MerchantNotificationService merchantNotificationService;

    /**
     * 创建通知内部接口控制器。
     *
     * @param supportNotificationService           支持回复通知业务服务
     * @param internalScopeTokenVerifier           服务间共享密钥校验器
     * @param couponExpiryNotificationService      优惠券到期提醒业务服务
     * @param reviewDiscussionNotificationService  评价评论提醒业务服务
     * @param violationNotificationService         平台治理警告通知业务服务
     * @param adminReportNotificationService       举报受理通知业务服务
     * @param adminBroadcastNotificationService    管理员群发站内信业务服务
     * @param merchantNotificationService          商家待办通知业务服务
     */
    public NotificationInternalController(SupportNotificationService supportNotificationService,
                                          InternalScopeTokenVerifier internalScopeTokenVerifier,
                                          CouponExpiryNotificationService couponExpiryNotificationService,
                                          ReviewDiscussionNotificationService reviewDiscussionNotificationService,
                                          ViolationNotificationService violationNotificationService,
                                          AdminReportNotificationService adminReportNotificationService,
                                          AdminBroadcastNotificationService adminBroadcastNotificationService,
                                          MerchantNotificationService merchantNotificationService) {
        this.supportNotificationService = supportNotificationService;
        this.internalScopeTokenVerifier = internalScopeTokenVerifier;
        this.couponExpiryNotificationService = couponExpiryNotificationService;
        this.reviewDiscussionNotificationService = reviewDiscussionNotificationService;
        this.violationNotificationService = violationNotificationService;
        this.adminReportNotificationService = adminReportNotificationService;
        this.adminBroadcastNotificationService = adminBroadcastNotificationService;
        this.merchantNotificationService = merchantNotificationService;
    }

    /**
     * 写入并推送支持回复站内信。
     *
     * @param internalToken 服务间共享密钥
     * @param request       幂等事件与正文
     * @return 处理成功响应
     */
    @PostMapping("/support-reply")
    public ApiResponse<Void> supportReply(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody SupportReplyNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        supportNotificationService.sendSupportReply(request);
        return ApiResponse.success(null);
    }

    /**
     * 写入并推送工单状态变更站内信。
     *
     * <p>工单受理或关闭事务提交后由反馈服务调用，与回复通知共用内部鉴权和幂等落库，
     * 区别只在通知类型与业务文案，学生端消息中心无需区分接口来源。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       幂等事件与正文
     * @return 处理成功响应
     */
    @PostMapping("/support-status")
    public ApiResponse<Void> supportStatus(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody SupportStatusNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        supportNotificationService.sendSupportStatus(request);
        return ApiResponse.success(null);
    }

    /**
     * 写入并推送优惠券到期提醒站内信。
     *
     * <p>由优惠券服务的扫描任务在券进入"到期前 24 小时"窗口时调用。该通知使用独立的
     * 类型与偏好分类，不写 order_id，与订单状态、工单通知互不影响。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       幂等事件、券记录与正文
     * @return 处理成功响应
     */
    @PostMapping("/coupon-expiring")
    public ApiResponse<Void> couponExpiring(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody CouponExpiryNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        couponExpiryNotificationService.sendExpiring(request);
        return ApiResponse.success(null);
    }

    /**
     * 写入并推送评价评论站内信。
     *
     * <p>由评论服务在评论或回复提交后调用。事件标识携带评论版本，
     * 同一版本重试不会重复通知；该通知使用独立的类型与偏好分类，
     * 不写 order_id，与订单、工单、优惠券提醒互不影响。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       幂等事件、评价标识与正文
     * @return 处理成功响应
     */
    @PostMapping("/review-discussion")
    public ApiResponse<Void> reviewDiscussion(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody ReviewDiscussionNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        reviewDiscussionNotificationService.send(request);
        return ApiResponse.success(null);
    }

    /**
     * 写入并推送平台治理警告站内信（违规处置方案 §3.2）。
     *
     * <p>由用户服务处罚升级制在首违警告时调用。事件标识取前科记录 ID，
     * 同一前科重试只落一条；分类为 SYSTEM，不受用户偏好控制、不可关闭。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       幂等事件与正文
     * @return 处理成功响应
     */
    @PostMapping("/violation-warning")
    public ApiResponse<Void> violationWarning(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody ViolationWarningNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        violationNotificationService.sendViolationWarning(request);
        return ApiResponse.success(null);
    }

    /**
     * 写入并推送举报受理站内信。
     *
     * <p>由用户服务在每次有效举报后为每个启用系统管理员调用。事件标识取举报记录 ID，
     * 同一条举报的重试只落一条消息；分类为 SYSTEM，管理员不能关闭。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       接收人、事件标识与举报事实
     * @return 处理成功响应
     */
    @PostMapping("/admin-report")
    public ApiResponse<Void> adminReport(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody AdminReportNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        adminReportNotificationService.send(request);
        return ApiResponse.success(null);
    }

    /**
     * 按管理员指定的收件人范围群发站内信。
     *
     * <p>调用方必须已经完成角色门禁与收件人解析，并控制单批不超过 500 人。批次标识
     * 与接收人编号共同构成幂等键，失败分片可以用同批次标识安全重试。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       批次标识、收件人编号与正文
     * @return 本批投递统计
     */
    @PostMapping("/broadcast")
    public ApiResponse<BroadcastNotificationResultVO> broadcast(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody BroadcastNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        return ApiResponse.success(adminBroadcastNotificationService.send(request));
    }

    /**
     * 写入一条商家待办站内信（新订单 / 退款待审批）。
     *
     * <p>收件人由订单服务按档口管理范围解析后逐人调用；事件标识必须稳定，
     * 同一收件人的重复投递由通知表唯一键吸收。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param request       收件人、事件标识与订单摘要
     * @return 处理成功响应
     */
    @PostMapping("/merchant")
    public ApiResponse<Void> merchant(
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken,
            @RequestBody MerchantNotificationRequest request) {
        internalScopeTokenVerifier.verify(internalToken);
        merchantNotificationService.send(request);
        return ApiResponse.success(null);
    }
}
