package com.hbue.ordering.comment.controller;

import com.hbue.ordering.comment.dto.CreateWindowReviewRequest;
import com.hbue.ordering.comment.dto.UpdateWindowReviewRequest;
import com.hbue.ordering.comment.service.WindowReviewService;
import com.hbue.ordering.comment.vo.WindowReviewPageVO;
import com.hbue.ordering.comment.vo.WindowReviewVO;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/comments/window-reviews")
@Validated
public class WindowReviewController {
    private final WindowReviewService reviews;

    public WindowReviewController(WindowReviewService reviews) {
        this.reviews = reviews;
    }

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<WindowReviewVO> create(@AuthenticationPrincipal Jwt jwt,
                                              @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreateWindowReviewRequest body) {
        return ApiResponse.success(reviews.create(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("username"),
                "Bearer " + jwt.getTokenValue(), key, body));
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<WindowReviewPageVO> mine(@AuthenticationPrincipal Jwt jwt,
                                                @RequestParam(name = "cursor", required = false) String cursor, @RequestParam(name = "limit", defaultValue = "20") int limit,
                                                @RequestParam(name = "score", required = false) Integer score,
                                                @RequestParam(name = "hasImages", required = false) Boolean hasImages) {
        return ApiResponse.success(reviews.page(Long.valueOf(jwt.getSubject()), null, cursor, limit, score, hasImages));
    }

    @GetMapping("/windows/{windowId}")
    public ApiResponse<WindowReviewPageVO> window(@PathVariable("windowId") @Positive Long windowId,
                                                  @RequestParam(name = "cursor", required = false) String cursor, @RequestParam(name = "limit", defaultValue = "20") int limit,
                                                  @RequestParam(name = "score", required = false) Integer score,
                                                  @RequestParam(name = "hasImages", required = false) Boolean hasImages) {
        return ApiResponse.success(reviews.page(null, windowId, cursor, limit, score, hasImages));
    }

    /**
     * 全平台评价流。
     *
     * <p>仅总经理可访问：该视图不限定档口，用来跨店查看最新评价与讨论。总经理对评价
     * 只有回复与隐藏讨论能力，本接口只读，不提供改删入口；改删已在控制器层对总经理关闭。</p>
     *
     * @param cursor    游标，为空表示第一页
     * @param limit     每页条数
     * @param score     评分筛选
     * @param hasImages 是否只看带图
     * @return 跨档口评价分页，条目携带所属档口编号
     */
    @GetMapping("/admin/platform")
    @PreAuthorize("hasRole('GENERAL_MANAGER')")
    public ApiResponse<WindowReviewPageVO> platform(
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "score", required = false) Integer score,
            @RequestParam(name = "hasImages", required = false) Boolean hasImages) {
        return ApiResponse.success(reviews.platformPage(cursor, limit, score, hasImages));
    }

    /**
     * 修改店铺评价。
     *
     * <p>角色注解只放行"可能管理评价"的三类角色；是否能改这一条由服务层判定：
     * 作者本人，或数据范围覆盖该档口的餐厅经理/档口负责人。系统管理员自 2026-12-04 起、
     * 总经理自 2026-12-05 起相继退出评价改删，避免"接口能调、页面无入口"的隐性权限；
     * 两者仍可回复与隐藏讨论，但修改/删除不再属于其内容治理能力。</p>
     *
     * @param jwt      当前用户令牌
     * @param reviewId 公开评价标识
     * @param body     修改参数
     * @return 修改后的评价视图
     */
    @PutMapping("/{reviewId}")
    @PreAuthorize("hasAnyRole('CUSTOMER','STALL_MANAGER','RESTAURANT_MANAGER')")
    @Audited(action = "REVIEW_UPDATE", targetType = "REVIEW", targetId = "#reviewId", roles = {"STALL_MANAGER", "RESTAURANT_MANAGER"})
    public ApiResponse<WindowReviewVO> revise(@AuthenticationPrincipal Jwt jwt,
                                              @PathVariable("reviewId") String reviewId,
                                              @Valid @RequestBody UpdateWindowReviewRequest body) {
        return ApiResponse.success(reviews.revise(Long.valueOf(jwt.getSubject()), roles(jwt), reviewId, body));
    }

    /**
     * 删除店铺评价（软删除）。
     *
     * <p>鉴权口径与修改一致；删除后评价立即从列表、评分与汇总中消失，记录保留用于追责。
     * 总经理与系统管理员不在角色表达式中，调用会直接 403，不能通过接口绕过页面收口。</p>
     *
     * @param jwt      当前用户令牌
     * @param reviewId 公开评价标识
     * @return 删除成功响应
     */
    @DeleteMapping("/{reviewId}")
    @PreAuthorize("hasAnyRole('CUSTOMER','STALL_MANAGER','RESTAURANT_MANAGER')")
    @Audited(action = "REVIEW_DELETE", targetType = "REVIEW", targetId = "#reviewId", roles = {"STALL_MANAGER", "RESTAURANT_MANAGER"})
    public ApiResponse<Void> remove(@AuthenticationPrincipal Jwt jwt,
                                    @PathVariable("reviewId") String reviewId) {
        reviews.remove(Long.valueOf(jwt.getSubject()), roles(jwt), reviewId);
        return ApiResponse.success(null);
    }

    /**
     * 读取令牌中的角色编码。
     *
     * <p>角色声明由认证服务签发、经资源服务器验签后填充，属于服务端事实；
     * 缺失时返回空集合，由服务层统一给出"只能操作自己的评价"的拒绝结果。</p>
     *
     * @param jwt 当前用户令牌
     * @return 角色编码集合，可能为空
     */
    private static java.util.List<String> roles(Jwt jwt) {
        java.util.List<String> roles = jwt.getClaimAsStringList("roles");
        return roles == null ? java.util.List.of() : roles;
    }

    @GetMapping("/windows/{windowId}/rating")
    public ApiResponse<com.hbue.ordering.comment.vo.WindowRatingVO> rating(@PathVariable("windowId") @Positive Long windowId) {
        return ApiResponse.success(reviews.rating(windowId));
    }

    /**
     * 只读全量概览；不返回用户标识，权限与既有公开评价查询保持一致。
     */
    @GetMapping("/windows/{windowId}/summary")
    public ApiResponse<com.hbue.ordering.comment.vo.ReviewSummaryVO> summary(
            @PathVariable("windowId") @Positive Long windowId) {
        return ApiResponse.success(reviews.summary(windowId));
    }
}
