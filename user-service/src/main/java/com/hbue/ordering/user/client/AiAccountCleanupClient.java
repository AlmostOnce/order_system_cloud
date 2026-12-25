package com.hbue.ordering.user.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.vo.AiAccountCleanupResultVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * AI 服务账号注销清理客户端。
 *
 * <p>账号到期注销时同步调用 ai-service 内部接口，清理该用户的长期偏好记忆向量、
 * 台账以及 L2 用户画像行。只在用户服务内部使用，必须携带共享内部令牌；远程失败按
 * fail-closed 处理，由注销事务回滚后重试。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@FeignClient(name = "ai-service", contextId = "aiAccountCleanupClient")
public interface AiAccountCleanupClient {

    /**
     * 清理指定用户的 AI 长期记忆与画像数据（幂等）。
     *
     * @param userId        用户内部编号
     * @param internalToken 服务间共享内部令牌
     * @return 清理结果（删除台账行数与画像清理标记）
     */
    @PostMapping("/internal/ai/users/{userId}/account-deletion/cleanup")
    ApiResponse<AiAccountCleanupResultVO> cleanup(
            @PathVariable("userId") Long userId,
            @RequestHeader("X-Internal-Token") String internalToken
    );
}
