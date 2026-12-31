package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.vo.CommentHideRequest;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.Map;

/**
 * 评论来源归属与举报处置隐藏客户端。
 *
 * <p>举报受理归属用户服务，而评论正文、所属档口与隐藏状态由评论服务持有，
 * 因此服务之间需要两个内部能力：</p>
 * <ol>
 *   <li>按讨论标识反查所属评价的档口与餐厅：学生提交评论举报时调用，把来源固化到
 *       {@code content_report.source_window_id / source_restaurant_id}，
 *       供食堂经理按自己的数据范围筛选举报；</li>
 *   <li>以举报处置来源隐藏讨论：经理或系统管理员在举报受理页执行「隐藏评论」时调用，
 *       用户服务不直接改动评论服务的数据。</li>
 * </ol>
 *
 * <p>两个能力都位于评论服务的 {@code /internal/comments/**} 前缀下，网关不转发该前缀，
 * 外部不可达；请求携带 {@code X-Internal-Token} 做服务间凭据校验。角色与数据范围
 * 仍由用户服务受理侧校验，评论服务只负责执行动作并写自己的审计。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@FeignClient(name = "comment-service", contextId = "commentSourceClient")
public interface CommentSourceClient {

    /**
     * 按讨论标识反查所属评价的档口与餐厅。
     *
     * @param internalToken 服务间共享密钥
     * @param discussionId  讨论公开标识
     * @return 含 windowId 与 restaurantId 的响应体
     */
    @GetMapping("/internal/comments/discussions/{discussionId}/source")
    ApiResponse<Map<String, Long>> findSource(
            @RequestHeader("X-Internal-Token") String internalToken,
            @PathVariable("discussionId") String discussionId
    );

    /**
     * 以举报处置来源隐藏一条讨论。
     *
     * <p>评论服务对已隐藏的讨论按幂等成功返回；作者已撤回的讨论返回冲突，
     * 失败一律通过异常返回，由用户服务放弃本次状态变更。</p>
     *
     * @param internalToken 服务间共享密钥
     * @param discussionId  被隐藏讨论的公开标识
     * @param request       处置来源与操作者编号
     * @return 无数据的成功响应
     */
    @PostMapping("/internal/comments/discussions/{discussionId}/hide")
    ApiResponse<Void> hideDiscussion(
            @RequestHeader("X-Internal-Token") String internalToken,
            @PathVariable("discussionId") String discussionId,
            @RequestBody CommentHideRequest request
    );
}
