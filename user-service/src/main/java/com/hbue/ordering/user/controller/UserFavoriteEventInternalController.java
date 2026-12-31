package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.user.service.FavoriteEventExportService;
import com.hbue.ordering.user.vo.FavoriteEventExportPageVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统计服务收藏榜历史回填专用的发件箱只读导出入口。
 *
 * <p>网关不转发 {@code /internal/**} 路径，直连仍必须通过内部共享令牌校验；
 * 导出内容包含用户内部编号，只允许受信任的后端服务消费，不得向学生端或管理端转发。</p>
 */
@RestController
@RequestMapping("/internal/users")
public class UserFavoriteEventInternalController {

    /**
     * 项目统一内部令牌校验器，缺失或不匹配一律拒绝。
     */
    private final InternalScopeTokenVerifier verifier;

    /**
     * 收藏事件只读导出服务，负责参数边界校验与分页组装。
     */
    private final FavoriteEventExportService export;

    /**
     * 注入令牌验证器与只读导出服务。
     *
     * @param verifier 内部令牌校验器
     * @param export   收藏事件导出服务
     */
    public UserFavoriteEventInternalController(InternalScopeTokenVerifier verifier,
                                               FavoriteEventExportService export) {
        this.verifier = verifier;
        this.export = export;
    }

    /**
     * 按发件箱编号递增返回一页历史收藏事件。
     *
     * @param token     内部服务共享凭据，缺失或不匹配由校验器拒绝
     * @param afterId   上一页末条编号，首屏默认 0
     * @param watermark 首屏省略、后续原样传回的首屏最大编号
     * @param limit     每页条数，服务层校验 1 至 500
     * @return 固定上界内的事件分页结果
     */
    @GetMapping("/favorite-events")
    public ApiResponse<FavoriteEventExportPageVO> favoriteEvents(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestParam(value = "afterId", defaultValue = "0") long afterId,
            @RequestParam(value = "watermark", required = false) Long watermark,
            @RequestParam(value = "limit", defaultValue = "200") int limit) {
        verifier.verify(token);
        return ApiResponse.success(export.list(afterId, watermark, limit));
    }
}
