package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiUserMemoryCleanupResponse;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 长期记忆内部接口，仅供 user-service 账号注销联动调用。
 *
 * <p>路径位于 {@code /internal/**}，网关不路由此前缀；Spring Security 放行匿名认证，
 * 由方法显式校验 {@code X-Internal-Token} 共享密钥。方法不接收用户 JWT，调用方
 * user-service 负责在账号到期注销流程中确认用户身份与阻断项。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@RestController
@RequestMapping("/internal/ai/users")
@Tag(name = "内部长期记忆接口")
public class AiUserMemoryInternalController {

    /** 长期记忆服务。 */
    private final AiUserMemoryService memoryService;

    /** 内部共享密钥校验器。 */
    private final InternalScopeTokenVerifier tokenVerifier;

    /**
     * 创建内部长期记忆控制器。
     *
     * @param memoryService 长期记忆服务
     * @param tokenVerifier 内部共享密钥校验器
     */
    public AiUserMemoryInternalController(AiUserMemoryService memoryService,
                                          InternalScopeTokenVerifier tokenVerifier) {
        this.memoryService = memoryService;
        this.tokenVerifier = tokenVerifier;
    }

    /**
     * 账号注销联动清理：删除该用户的长期记忆向量、台账与 L2 用户画像。
     *
     * <p>幂等：重复调用不会报错；Milvus 或数据库失败时返回 503 且保留 DELETING 标记，
     * 由 user-service 事务回滚重试与 ai-service 定时重试任务共同收敛。</p>
     *
     * @param token  服务间共享密钥
     * @param userId 被注销用户内部编号
     * @return 清理结果（删除台账行数与画像清理标记）
     */
    @PostMapping("/{userId}/account-deletion/cleanup")
    @AuditCoverageExempt("服务间内部清理调用，账号注销审计由 user-service 记录")
    public ApiResponse<AiUserMemoryCleanupResponse> cleanup(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @PathVariable("userId") Long userId) {
        tokenVerifier.verify(token);
        return ApiResponse.success(memoryService.cleanupUser(userId == null ? 0L : userId));
    }
}
