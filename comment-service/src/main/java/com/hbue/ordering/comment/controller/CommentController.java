package com.hbue.ordering.comment.controller;

import com.hbue.ordering.comment.api.ProductRatingVO;
import com.hbue.ordering.comment.dto.CreateCommentRequest;
import com.hbue.ordering.comment.dto.UpdateCommentRequest;
import com.hbue.ordering.comment.service.CommentService;
import com.hbue.ordering.comment.service.RatingSummaryService;
import com.hbue.ordering.comment.vo.AdminProductCommentPageVO;
import com.hbue.ordering.comment.vo.CommentPageVO;
import com.hbue.ordering.comment.vo.CommentVO;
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
@RequestMapping("/comments")
@Validated
public class CommentController {
    private final CommentService comments;
    private final RatingSummaryService ratings;

    public CommentController(CommentService comments, RatingSummaryService ratings) {
        this.comments = comments;
        this.ratings = ratings;
    }

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<CommentVO> create(@AuthenticationPrincipal Jwt jwt,
                                         @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CreateCommentRequest body) {
        return ApiResponse.success(comments.create(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("username"),
                "Bearer " + jwt.getTokenValue(), key, body));
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<CommentPageVO> mine(@AuthenticationPrincipal Jwt jwt,
                                           @RequestParam(name = "cursor", required = false) String cursor, @RequestParam(name = "limit", defaultValue = "20") int limit,
                                           @RequestParam(name = "score", required = false) Integer score,
                                           @RequestParam(name = "hasImages", required = false) Boolean hasImages) {
        return ApiResponse.success(comments.page(Long.valueOf(jwt.getSubject()), null, cursor, limit, score, hasImages));
    }

    @GetMapping("/products/{productId}")
    public ApiResponse<CommentPageVO> product(@PathVariable("productId") @Positive Long productId,
                                              @RequestParam(name = "cursor", required = false) String cursor, @RequestParam(name = "limit", defaultValue = "20") int limit,
                                              @RequestParam(name = "score", required = false) Integer score,
                                              @RequestParam(name = "hasImages", required = false) Boolean hasImages) {
        return ApiResponse.success(comments.page(null, productId, cursor, limit, score, hasImages));
    }

    @GetMapping("/products/{productId}/rating")
    public ApiResponse<ProductRatingVO> rating(@PathVariable("productId") @Positive Long productId) {
        return ApiResponse.success(ratings.get(productId));
    }

    /**
     * 管理端按管理范围分页查询菜品评价。
     *
     * <p>仅餐厅经理与总经理可访问：角色注解负责接口门禁，服务层再次校验经理角色并按
     * 用户数据范围收敛窗口（指定 {@code windowId} 校验覆盖，不传则按可见窗口集合过滤），
     * 跨范围查询返回 403。筛选口径与公开评价列表一致：评分只接受 1 或 5，带图筛选在
     * 图片标记未回填时返回 503；游标与范围或筛选不匹配返回 400 提示重新加载。</p>
     *
     * @param jwt       当前用户令牌
     * @param windowId  档口筛选，为空表示按操作者全部可见范围查询
     * @param cursor    游标，为空表示第一页
     * @param limit     每页条数，1–50
     * @param score     评分筛选，仅支持 1 或 5
     * @param hasImages 是否只看带图
     * @return 管理端菜品评价分页，条目含菜品与档口名称
     */
    @GetMapping("/admin/products")
    @PreAuthorize("hasAnyRole('RESTAURANT_MANAGER','GENERAL_MANAGER')")
    public ApiResponse<AdminProductCommentPageVO> adminProducts(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "windowId", required = false) @Positive Long windowId,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "score", required = false) Integer score,
            @RequestParam(name = "hasImages", required = false) Boolean hasImages) {
        return ApiResponse.success(comments.adminPage(Long.valueOf(jwt.getSubject()), roles(jwt),
                windowId, cursor, limit, score, hasImages));
    }

    @GetMapping("/{commentId}")
    public ApiResponse<CommentVO> detail(@PathVariable("commentId") String id) {
        return ApiResponse.success(comments.detail(id));
    }

    /**
     * 修改菜品评价。
     *
     * <p>角色注解放行作者本人、餐厅经理与总经理，是否能改这一条由服务层按范围判定：
     * 作者本人，或数据范围覆盖评价所属档口的餐厅经理/总经理。按 2026-12-30 确认的口径，
     * 店主退出评价改删（直接调用返回 403），系统管理员不参与评价管理。</p>
     *
     * @param jwt       当前用户令牌
     * @param commentId 公开评价标识
     * @param body      修改参数
     * @return 修改后的评价视图
     */
    @PutMapping("/{commentId}")
    @PreAuthorize("hasAnyRole('CUSTOMER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @Audited(action = "COMMENT_UPDATE", targetType = "COMMENT", targetId = "#commentId", roles = {"RESTAURANT_MANAGER", "GENERAL_MANAGER"})
    public ApiResponse<CommentVO> revise(@AuthenticationPrincipal Jwt jwt,
                                         @PathVariable("commentId") String commentId,
                                         @Valid @RequestBody UpdateCommentRequest body) {
        return ApiResponse.success(comments.revise(Long.valueOf(jwt.getSubject()), roles(jwt), commentId, body));
    }

    /**
     * 删除菜品评价（软删除）。
     *
     * <p>鉴权口径与修改一致；店主与系统管理员不在角色表达式中，直接调用返回 403。
     * 删除后评价立即从列表、评分与汇总中消失，记录保留用于追责。</p>
     *
     * @param jwt       当前用户令牌
     * @param commentId 公开评价标识
     * @return 删除成功响应
     */
    @DeleteMapping("/{commentId}")
    @PreAuthorize("hasAnyRole('CUSTOMER','RESTAURANT_MANAGER','GENERAL_MANAGER')")
    @Audited(action = "COMMENT_DELETE", targetType = "COMMENT", targetId = "#commentId", roles = {"RESTAURANT_MANAGER", "GENERAL_MANAGER"})
    public ApiResponse<Void> remove(@AuthenticationPrincipal Jwt jwt,
                                    @PathVariable("commentId") String commentId) {
        comments.remove(Long.valueOf(jwt.getSubject()), roles(jwt), commentId);
        return ApiResponse.success(null);
    }

    /**
     * 读取令牌中的角色编码。
     *
     * <p>角色声明由认证服务签发、经资源服务器验签后填充，属于服务端事实；
     * 缺失时返回空集合而不是抛异常，由服务层统一给出"只能操作自己的评价"的拒绝结果。</p>
     *
     * @param jwt 当前用户令牌
     * @return 角色编码集合，可能为空
     */
    private static java.util.List<String> roles(Jwt jwt) {
        java.util.List<String> roles = jwt.getClaimAsStringList("roles");
        return roles == null ? java.util.List.of() : roles;
    }

    /**
     * 只读全量概览；不返回用户标识，权限与既有公开评价查询保持一致。
     */
    @GetMapping("/products/{productId}/summary")
    public ApiResponse<com.hbue.ordering.comment.vo.ReviewSummaryVO> summary(
            @PathVariable("productId") @Positive Long productId) {
        return ApiResponse.success(comments.summary(productId));
    }
}
