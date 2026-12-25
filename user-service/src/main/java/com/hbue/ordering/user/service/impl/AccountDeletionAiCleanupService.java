package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.AiAccountCleanupClient;
import com.hbue.ordering.user.client.vo.AiAccountCleanupResultVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 账号注销时清理 AI 侧个人数据（L3 长期记忆向量/台账 + L2 用户画像）。
 *
 * <p>AI 数据属于强个人数据，账号注销完成后必须同步删除，否则「被遗忘权」不成立。
 * 远程调用失败按 fail-closed 处理：抛出 503 让注销事务回滚，账号保持待生效状态，
 * 扫描任务下一轮自动重试；同时记录 ERROR 级别告警日志。ai-service 侧清理接口幂等，
 * 内部还会把该用户台账标记为 DELETING 并由本地定时任务重试，形成双保险。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Service
public class AccountDeletionAiCleanupService {

    /** 日志只记录用户 ID 与异常类型，不记录内部令牌。 */
    private static final Logger log = LoggerFactory.getLogger(AccountDeletionAiCleanupService.class);

    /** AI 服务内部清理客户端。 */
    private final AiAccountCleanupClient aiClient;

    /** 服务间共享内部令牌；未配置时拒绝发起远程调用。 */
    private final String internalToken;

    /**
     * 创建 AI 侧注销清理服务。
     *
     * @param aiClient      AI 服务内部清理客户端
     * @param internalToken 服务间共享内部令牌
     */
    public AccountDeletionAiCleanupService(AiAccountCleanupClient aiClient,
                                           @Value("${internal.scope.token:}") String internalToken) {
        this.aiClient = aiClient;
        this.internalToken = internalToken;
    }

    /**
     * 清理指定用户在 AI 服务的长期记忆与画像数据。
     *
     * @param userId 用户内部编号
     * @throws BusinessException 内部令牌缺失、远程失败或响应非成功码时抛出 503，
     *                           由调用方事务回滚后重试
     */
    public void cleanup(Long userId) {
        if (internalToken == null || internalToken.isBlank()) {
            log.error("账号注销 AI 数据清理失败：内部调用令牌未配置，userId={}", userId);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清理账号关联数据，请稍后重试");
        }
        try {
            ApiResponse<AiAccountCleanupResultVO> response = aiClient.cleanup(userId, internalToken);
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null || !response.getData().isProfileCleaned()) {
                log.error("账号注销 AI 数据清理未完成，userId={}，responseCode={}",
                        userId, response == null ? "null" : response.getCode());
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清理账号关联数据，请稍后重试");
            }
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            // Feign 连接失败、超时或 ai-service 返回 5xx 统一按服务不可用处理并告警。
            log.error("账号注销 AI 数据清理失败，userId={}，原因={}", userId, exception.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清理账号关联数据，请稍后重试");
        }
    }
}
