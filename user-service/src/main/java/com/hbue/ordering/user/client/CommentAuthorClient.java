package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.Map;

/**
 * 评论作者反查客户端。
 *
 * <p>举报评论、头像或昵称时，用户服务需要把举报定位到"谁写的这条评论"。
 * 公开评论视图不返回作者标识，因此经内部接口取作者内部编号，再由本地用户库
 * 换算成对外 UUID 与昵称。反查失败不阻断举报——队列里保留内容快照，
 * 管理员仍可受理，只是无法一键跳到账号页。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@FeignClient(name = "comment-service", contextId = "commentAuthorClient")
public interface CommentAuthorClient {

    /**
     * 按评论公开标识读取作者内部编号。
     *
     * @param internalToken 服务间共享密钥
     * @param discussionId  评论公开标识
     * @return 形如 {@code {"authorId": 123}} 的响应体
     */
    @GetMapping("/internal/comments/discussions/{discussionId}/author")
    ApiResponse<Map<String, Object>> findAuthor(
            @RequestHeader("X-Internal-Token") String internalToken,
            @PathVariable("discussionId") String discussionId
    );
}
