package com.hbue.ordering.comment.controller;

import com.hbue.ordering.comment.client.CommentWindowClient;
import com.hbue.ordering.comment.client.vo.CommentWindowInfoVO;
import com.hbue.ordering.comment.mapper.ReviewDiscussionMapper;
import com.hbue.ordering.comment.model.ReviewDiscussionDO;
import com.hbue.ordering.comment.service.ReviewDiscussionService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 评论举报处置内部接口（仅供服务间调用）。
 *
 * <p>举报受理归属用户服务（user-service），而评论正文与状态由评论服务持有，因此提供两个内部能力：</p>
 * <ol>
 *   <li>按讨论标识反查所属评价的档口与餐厅：举报提交时用户服务调用并固化到
 *       {@code content_report.source_window_id / source_restaurant_id}，供食堂经理按餐厅范围筛选；</li>
 *   <li>以举报处置来源隐藏讨论：用户在举报受理页执行隐藏动作时由用户服务调用，
 *       避免在用户服务里直接操作评论服务数据库。</li>
 * </ol>
 *
 * <p>路径不在网关 {@code /api/**} 路由内，外部不可达；仍校验 {@code X-Internal-Token}，
 * 防止内网横向调用。角色与数据范围由用户服务受理侧校验并在审计中留痕；本控制器只做
 * 凭据校验、参数校验与归属查询。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@RestController
@RequestMapping("/internal/comments")
public class CommentModerationInternalController {

    /**
     * 当前类日志对象，只记录讨论标识与窗口标识，不记录内部令牌。
     */
    private static final Logger log = LoggerFactory.getLogger(CommentModerationInternalController.class);

    /**
     * 内部调用共享密钥校验器。
     */
    private final InternalScopeTokenVerifier verifier;

    /**
     * 讨论表只读查询，用于定位讨论与所属窗口。
     */
    private final ReviewDiscussionMapper discussions;

    /**
     * 档口内部查询客户端，用于把窗口编号换算成餐厅编号。
     */
    private final CommentWindowClient windowClient;

    /**
     * 评论业务服务，执行屏蔽状态迁移与审计。
     */
    private final ReviewDiscussionService service;

    /**
     * 服务间共享内部令牌，调用商品服务内部接口时需要原样携带。
     */
    private final String internalToken;

    /**
     * 创建评论举报处置内部接口。
     *
     * @param verifier      内部调用共享密钥校验器
     * @param discussions   讨论表只读查询
     * @param windowClient  档口内部查询客户端
     * @param service       评论业务服务
     * @param internalToken 服务间共享内部令牌
     */
    public CommentModerationInternalController(InternalScopeTokenVerifier verifier,
                                               ReviewDiscussionMapper discussions,
                                               CommentWindowClient windowClient,
                                               ReviewDiscussionService service,
                                               @Value("${internal.scope.token:}") String internalToken) {
        this.verifier = verifier;
        this.discussions = discussions;
        this.windowClient = windowClient;
        this.service = service;
        this.internalToken = internalToken;
    }

    /**
     * 按讨论标识反查所属评价的窗口与餐厅。
     *
     * <p>讨论行写入时冗余了评价所属窗口，餐厅归属必须由商品服务权威映射提供。
     * 讨论不存在返回 404；窗口缺失、商品服务调用失败或返回非成功响应统一按 503
     * 抛出，让用户服务把来源窗口/餐厅记为 NULL（历史兜底口径），而不是写入错误的餐厅。</p>
     *
     * @param token        服务间共享密钥
     * @param discussionId 讨论公开标识
     * @return 含 windowId 与 restaurantId 的响应体
     */
    @GetMapping("/discussions/{discussionId}/source")
    public ApiResponse<Map<String, Long>> source(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("discussionId") String discussionId
    ) {
        verifier.verify(token);
        ReviewDiscussionDO row = discussions.byId(discussionId);
        if (row == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "评论不存在或已删除");
        }
        Long windowId = row.windowId();
        if (windowId == null || windowId <= 0) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认评论所属餐厅，请稍后重试");
        }
        if (internalToken == null || internalToken.isBlank()) {
            log.warn("内部调用凭据未配置，无法查询档口归属，discussionId={}", discussionId);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认评论所属餐厅，请稍后重试");
        }
        ApiResponse<CommentWindowInfoVO> response;
        try {
            response = windowClient.getWindow(windowId, internalToken);
        } catch (RuntimeException exception) {
            log.warn("查询档口归属失败，discussionId={}, windowId={}", discussionId, windowId, exception);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认评论所属餐厅，请稍后重试");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null || response.getData().restaurantId() == null) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认评论所属餐厅，请稍后重试");
        }
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("windowId", windowId);
        result.put("restaurantId", response.getData().restaurantId());
        return ApiResponse.success(result);
    }

    /**
     * 以举报处置来源隐藏一条讨论。
     *
     * <p>请求必须携带操作者编号与 {@code REPORT:<reportId>} 来源，服务层校验后执行
     * 状态迁移并写审计。已隐藏的讨论按幂等成功返回，作者已撤回的讨论返回冲突；
     * 任何失败都会通过异常向上返回，由用户服务回滚举报状态变更。</p>
     *
     * @param token        服务间共享密钥
     * @param discussionId 被隐藏讨论的公开标识
     * @param request      处置来源与操作者编号
     * @return 无数据的成功响应
     */
    @PostMapping("/discussions/{discussionId}/hide")
    public ApiResponse<Void> hide(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("discussionId") String discussionId,
            @RequestBody(required = false) HideDiscussionRequest request
    ) {
        verifier.verify(token);
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "处置参数不能为空");
        }
        service.hideForReport(request.operatorId(), request.source(), discussionId);
        return ApiResponse.success(null);
    }

    /**
     * 内部隐藏讨论请求体。
     *
     * @param source     处置来源，固定为 {@code REPORT:<reportId>}
     * @param operatorId 发起处置的管理员用户编号
     */
    public record HideDiscussionRequest(String source, Long operatorId) {
    }
}
