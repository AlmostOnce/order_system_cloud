package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiNotificationChatClient;
import com.hbue.ordering.ai.client.dto.AiChatTurnPayload;
import com.hbue.ordering.ai.client.dto.AiConversationPayload;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.ai.model.AiMessageOutboxDO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.redis.ScheduledTaskLock;
import com.hbue.ordering.common.response.ApiResponse;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 展示消息投递器：把投递任务送到通知服务落库。
 *
 * <p>触发方式是定时扫描而非请求内同步调用。原因是前端用 HTTP 响应直接渲染 AI 回答，
 * 消息页里的展示消息允许稍晚到达；同步调用会把通知服务的延迟叠加到回答耗时上，
 * 而且通知服务故障时会让已经生成的回答无法返回。</p>
 *
 * <p><strong>顺序保证</strong>：同一会话的多轮对话必须按生成顺序落库，否则回答可能
 * 先于提问出现在消息页。这里用共享调度租约保证同一时刻只有一个实例在投递，配合
 * 「按主键升序扫描、单批内顺序投递」，顺序在多实例部署下依然成立。</p>
 *
 * <p><strong>失败行为</strong>：单条任务投递失败不影响同批其它任务；失败按指数退避
 * 安排下次投递，尝试次数达到上限后不再被扫描（记录留在表里，需人工排查）。租约
 * 获取不到或内部令牌缺失时整轮跳过，消息排队等待，不做无锁并行。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Component
public class AiMessageOutboxPublisher {

    /**
     * 日志对象。只记录标识、次数与异常类型，不记录对话正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiMessageOutboxPublisher.class);

    /**
     * 调度租约的任务名，多实例间保持一致。
     */
    private static final String LOCK_TASK = "ai-message-outbox";

    /**
     * 失败原因摘要的列宽上限。
     */
    private static final int LAST_ERROR_MAX_CHARS = 500;

    /**
     * 永久性失败的业务码：请求本身不合法或被拒绝，重试不会改变结果。
     */
    private static final String CODE_INVALID_PARAM = "COMMON_400";

    /**
     * 永久性失败的业务码：无权限，例如会话标识已被他人占用。
     */
    private static final String CODE_FORBIDDEN = "COMMON_403";

    /**
     * 不可重试的投递失败。
     *
     * <p>与「下游暂时不可用」区分开：这类失败重投多少次都不会成功，继续重试只会
     * 放大无效调用，因此直接置为死信并记录原因，等待人工排查。</p>
     */
    private static final class PermanentDeliveryException extends IllegalStateException {

        /**
         * 创建不可重试的失败。
         *
         * @param message 失败原因
         */
        PermanentDeliveryException(String message) {
            super(message);
        }
    }

    /**
     * 投递任务数据访问。
     */
    private final AiMessageOutboxMapper outboxMapper;

    /**
     * 通知服务聊天内部接口客户端。
     */
    private final AiNotificationChatClient notificationChatClient;

    /**
     * 业务参数配置。
     */
    private final AiProperties properties;

    /**
     * 共享调度租约，保证多实例下同一时刻只有一个在投递。
     */
    private final ScheduledTaskLock scheduledTaskLock;

    /**
     * 服务间共享密钥，调用通知服务内部接口时通过 X-Internal-Token 传递。
     */
    private final String internalScopeToken;

    /**
     * 创建投递器。
     *
     * @param outboxMapper           投递任务数据访问
     * @param notificationChatClient 通知服务聊天内部接口客户端
     * @param properties             业务参数配置
     * @param scheduledTaskLock      共享调度租约
     * @param internalScopeToken     服务间共享密钥
     */
    public AiMessageOutboxPublisher(AiMessageOutboxMapper outboxMapper,
                                    AiNotificationChatClient notificationChatClient,
                                    AiProperties properties,
                                    ScheduledTaskLock scheduledTaskLock,
                                    @Value("${internal.scope.token:}") String internalScopeToken) {
        this.outboxMapper = outboxMapper;
        this.notificationChatClient = notificationChatClient;
        this.properties = properties;
        this.scheduledTaskLock = scheduledTaskLock;
        this.internalScopeToken = internalScopeToken;
    }

    /**
     * 扫描并投递到期的展示消息任务。
     *
     * <p>调度间隔来自配置，默认 3 秒一轮。轮次间隔不需要精确：展示消息晚几十秒到达
     * 不影响体验，真正需要保证的是同一会话内的先后顺序。</p>
     */
    @Scheduled(fixedDelayString = "${ai.message-outbox.scan-interval-ms:3000}")
    public void publishPendingTurns() {
        AiProperties.MessageOutbox config = properties.getMessageOutbox();
        if (!config.isEnabled()) {
            return;
        }
        if (internalScopeToken == null || internalScopeToken.isBlank()) {
            // 令牌缺失属于配置错误：整轮跳过而不是把消息重试到死信，配置补齐后自动恢复。
            log.error("未配置 internal.scope.token，本轮跳过展示消息投递");
            return;
        }
        ScheduledTaskLock.Lease lease = scheduledTaskLock.tryAcquire(
                LOCK_TASK, Duration.ofSeconds(config.getLockLeaseSeconds()));
        if (lease == null) {
            // 另一个实例正在投递，或 Redis 不可用；本轮跳过，等待下一轮。
            return;
        }
        try (lease) {
            deliverBatch(config);
        }
    }

    /**
     * 投递一批到期任务。
     *
     * @param config 投递参数
     */
    private void deliverBatch(AiProperties.MessageOutbox config) {
        List<AiMessageOutboxDO> pending;
        try {
            pending = outboxMapper.selectPending(LocalDateTime.now(), config.getMaxAttempts(), config.getBatchSize());
        } catch (RuntimeException failure) {
            log.warn("扫描展示消息投递任务失败，本轮跳过，exceptionType={}", failure.getClass().getSimpleName());
            return;
        }
        for (AiMessageOutboxDO row : pending) {
            deliver(row, config);
        }
    }

    /**
     * 投递单条任务。
     *
     * @param row    投递任务
     * @param config 投递参数
     */
    private void deliver(AiMessageOutboxDO row, AiProperties.MessageOutbox config) {
        try {
            String conversationUuid = resolveConversationUuid(row);
            ApiResponse<Void> response = notificationChatClient.appendAiTurn(
                    internalScopeToken,
                    new AiChatTurnPayload(
                            row.getUserId(),
                            conversationUuid,
                            row.getUserMessageUuid(),
                            row.getMessageUuid(),
                            row.getUserMessage(),
                            row.getAssistantMessage(),
                            row.getAiScene(),
                            row.getAiModel(),
                            row.getInputTokens(),
                            row.getOutputTokens(),
                            null));
            requireSuccess(response, "写入 AI 对话消息");
            outboxMapper.markDelivered(row.getId(), LocalDateTime.now());
        } catch (RuntimeException failure) {
            scheduleRetry(row, config, failure);
        }
    }

    /**
     * 创建或获取展示会话，返回实际生效的会话标识。
     *
     * <p>通知侧按「同一顾客只保留一个 AI 会话」的规则处理：顾客此前已有 AI 会话时，
     * 返回的是那个会话的标识而不是本次请求的标识，因此消息必须写进返回值指向的会话，
     * 否则会出现「会话不存在」。</p>
     *
     * @param row 投递任务
     * @return 实际生效的会话标识
     */
    private String resolveConversationUuid(AiMessageOutboxDO row) {
        ApiResponse<String> response = notificationChatClient.openAiConversation(
                internalScopeToken,
                new AiConversationPayload(row.getUserId(), row.getConversationId()));
        requireSuccess(response, "创建 AI 会话");
        String conversationUuid = response.getData();
        if (conversationUuid == null || conversationUuid.isBlank()) {
            throw new IllegalStateException("通知服务未返回 AI 会话标识");
        }
        return conversationUuid;
    }

    /**
     * 校验业务响应码。HTTP 200 但业务码不是成功时同样视为失败，避免把失败当成功记账。
     *
     * @param response 业务响应
     * @param action   动作描述，用于失败摘要
     */
    private void requireSuccess(ApiResponse<?> response, String action) {
        if (response == null) {
            throw new IllegalStateException(action + "：未收到响应");
        }
        if (CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            return;
        }
        String reason = action + "：业务码 " + response.getCode();
        // 参数不合法与无权限重投也不会成功，直接判为永久失败。
        if (CODE_INVALID_PARAM.equals(response.getCode()) || CODE_FORBIDDEN.equals(response.getCode())) {
            throw new PermanentDeliveryException(reason);
        }
        throw new IllegalStateException(reason);
    }

    /**
     * 安排退避重试。
     *
     * @param row      投递任务
     * @param config   投递参数
     * @param failure  失败异常
     */
    private void scheduleRetry(AiMessageOutboxDO row, AiProperties.MessageOutbox config, RuntimeException failure) {
        int attempts = (row.getAttempts() == null ? 0 : row.getAttempts()) + 1;
        String reason = describeFailure(failure);
        LocalDateTime nextAttemptAt;
        int recordedAttempts = attempts;
        if (failure instanceof PermanentDeliveryException) {
            // 永久失败：把尝试次数直接写到达标上限，这条记录不会再被扫描，等价于死信。
            recordedAttempts = config.getMaxAttempts();
            nextAttemptAt = LocalDateTime.now();
        } else {
            long delayMillis = Math.min(
                    config.getBaseRetryDelayMs() * (long) Math.pow(2, Math.max(0, attempts - 1)),
                    config.getMaxRetryDelayMs());
            nextAttemptAt = LocalDateTime.now().plusNanos(delayMillis * 1_000_000L);
        }
        try {
            outboxMapper.markFailed(row.getId(), recordedAttempts, nextAttemptAt, reason);
        } catch (RuntimeException failureAgain) {
            log.warn("更新投递任务失败状态失败，eventUuid={}，exceptionType={}",
                    row.getEventUuid(), failureAgain.getClass().getSimpleName());
        }
        if (recordedAttempts >= config.getMaxAttempts()) {
            // 达到上限后不再被扫描：记录留在表里等待人工排查，不静默丢弃。
            log.error("展示消息投递已停止重投，eventUuid={}，conversationId={}，attempts={}，reason={}",
                    row.getEventUuid(), row.getConversationId(), recordedAttempts, reason);
        } else {
            log.warn("展示消息投递失败，等待重投，eventUuid={}，conversationId={}，attempts={}，nextAttemptAt={}，reason={}",
                    row.getEventUuid(), row.getConversationId(), attempts, nextAttemptAt, reason);
        }
    }

    /**
     * 概括失败原因。
     *
     * <p>只保留可定位问题的信息：HTTP 状态码、业务码或异常类型。不写入异常原始文本，
     * 因为 Feign 的异常文本可能带上响应体，响应体里可能有对话内容。</p>
     *
     * @param failure 失败异常
     * @return 失败原因摘要
     */
    private String describeFailure(RuntimeException failure) {
        String reason;
        if (failure instanceof FeignException feignFailure) {
            reason = "HTTP " + feignFailure.status();
        } else if (failure instanceof IllegalStateException) {
            reason = failure.getMessage();
        } else {
            reason = failure.getClass().getSimpleName();
        }
        if (reason == null || reason.isBlank()) {
            reason = failure.getClass().getSimpleName();
        }
        return reason.length() > LAST_ERROR_MAX_CHARS ? reason.substring(0, LAST_ERROR_MAX_CHARS) : reason;
    }
}
