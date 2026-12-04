package com.hbue.ordering.comment.controller;

import com.hbue.ordering.comment.mapper.ReviewDiscussionMapper;
import com.hbue.ordering.comment.model.ReviewDiscussionDO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 评论作者反查（仅供服务间调用）。
 *
 * <p>举报提交时，用户服务需要知道"这条评论是谁写的"才能把举报定位到账号。
 * 公开评论视图刻意不返回作者内部编号与对外标识，因此单独开一个内部接口：
 * 输入评论公开标识，输出作者内部编号，由调用方（用户服务）在自己的库里
 * 换算成对外 UUID 与昵称。</p>
 *
 * <p>路径不在网关 {@code /api/**} 路由内，外部不可达；仍校验 {@code X-Internal-Token}，
 * 避免内网横向调用。已撤回或已屏蔽的评论同样返回作者：举报时内容快照已留存，
 * 对象事后被撤回不影响管理员定位当事人。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@RestController
@RequestMapping("/internal/comments")
public class CommentAuthorInternalController {

    private final InternalScopeTokenVerifier verifier;
    private final ReviewDiscussionMapper discussions;

    public CommentAuthorInternalController(InternalScopeTokenVerifier verifier,
                                           ReviewDiscussionMapper discussions) {
        this.verifier = verifier;
        this.discussions = discussions;
    }

    /**
     * 按评论公开标识读取作者内部编号。
     *
     * @param token        服务间共享密钥
     * @param discussionId 评论公开标识
     * @return 只含 authorId 的响应体
     */
    @GetMapping("/discussions/{discussionId}/author")
    public ApiResponse<Map<String, Long>> author(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("discussionId") String discussionId
    ) {
        verifier.verify(token);
        ReviewDiscussionDO row = discussions.byId(discussionId);
        if (row == null || row.authorId() == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "评论不存在或已删除");
        }
        return ApiResponse.success(Map.of("authorId", row.authorId()));
    }
}
