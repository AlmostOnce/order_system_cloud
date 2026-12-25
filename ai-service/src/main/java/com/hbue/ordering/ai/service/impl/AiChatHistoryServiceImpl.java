package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiNotificationChatClient;
import com.hbue.ordering.ai.client.dto.AiCustomerHistoryPayload;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiChatHistoryMessage;
import com.hbue.ordering.ai.dto.AiChatHistoryResponse;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.ai.model.AiMessageOutboxDO;
import com.hbue.ordering.ai.service.AiChatHistoryService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 清空 AI 对话历史实现。
 *
 * <p>执行顺序固定为「ai_db 会话与投递账本 → 通知侧展示会话与消息」：先删 ai_db 可保证
 * 待投递记录不会在清空后继续写回通知侧；通知侧调用失败时向上返回可重试错误，用户重试
 * 会再次执行（两侧删除均幂等）。只记录会话数量与异常类型，不记录对话正文。</p>
 *
 * <p>清理范围边界（2026-12-25 拍板解耦）：本入口只清理「对话历史」（模型上下文会话、
 * 投递账本与通知侧展示消息），<strong>不再连带删除 L3 长期偏好记忆</strong>。
 * 长期偏好是用户显式确认保存的事实（如忌口、口味偏好），与短期聊天记录性质不同；
 * 误删后用户无法从聊天记录恢复。长期偏好统一永久保存，用户可通过
 * {@code /ai/memory} 接口单独查看、单删或全清，账号注销仍走独立的注销清理链路删除 L3。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class AiChatHistoryServiceImpl implements AiChatHistoryService {

    /** 历史接口单次返回的最大轮数；一轮包含用户提问与 AI 回答两条气泡。 */
    private static final int HISTORY_MAX_TURNS = 50;

    /** 日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(AiChatHistoryServiceImpl.class);

    /** 会话服务，按用户索引定位并删除模型上下文会话。 */
    private final SessionService sessionService;

    /** 业务参数配置，提供用户归属属性名。 */
    private final AiProperties properties;

    /** 展示消息投递账本数据访问。 */
    private final AiMessageOutboxMapper outboxMapper;

    /** 通知服务聊天内部接口客户端。 */
    private final AiNotificationChatClient notificationChatClient;

    /** 服务间共享密钥。 */
    private final String internalScopeToken;

    /**
     * 创建清空历史服务。
     *
     * <p>不再注入 {@code AiUserMemoryService}：从依赖结构上保证清空对话历史不会误删 L3 长期偏好。</p>
     *
     * @param sessionService         会话服务
     * @param properties             业务参数配置
     * @param outboxMapper           投递账本数据访问
     * @param notificationChatClient 通知服务内部客户端
     * @param internalScopeToken     服务间共享密钥
     */
    public AiChatHistoryServiceImpl(SessionService sessionService, AiProperties properties,
                                    AiMessageOutboxMapper outboxMapper,
                                    AiNotificationChatClient notificationChatClient,
                                    @Value("${internal.scope.token:}") String internalScopeToken) {
        this.sessionService = sessionService;
        this.properties = properties;
        this.outboxMapper = outboxMapper;
        this.notificationChatClient = notificationChatClient;
        this.internalScopeToken = internalScopeToken;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiChatHistoryResponse history(long userId, String sceneCode) {
        String scene = resolveScene(sceneCode).getCode();
        String conversationId;
        List<AiMessageOutboxDO> rows;
        try {
            conversationId = outboxMapper.selectLatestConversationId(userId, scene);
            if (conversationId == null || conversationId.isBlank()) {
                return new AiChatHistoryResponse("", List.of());
            }
            rows = outboxMapper.selectRecentByConversation(userId, scene, conversationId, HISTORY_MAX_TURNS);
        } catch (RuntimeException failure) {
            log.warn("读取助手历史失败，userId={}，scene={}，exceptionType={}",
                    userId, scene, failure.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法读取对话历史，请稍后重试");
        }
        if (rows == null || rows.isEmpty()) {
            return new AiChatHistoryResponse("", List.of());
        }
        // 查询按主键倒序取最近若干轮，这里翻转为时间升序，前端直接顺序渲染。
        List<AiMessageOutboxDO> ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        List<AiChatHistoryMessage> messages = new ArrayList<>(ordered.size() * 2);
        for (AiMessageOutboxDO row : ordered) {
            messages.add(new AiChatHistoryMessage(row.getUserMessageUuid(), "USER",
                    row.getUserMessage() == null ? "" : row.getUserMessage(), row.getCreatedAt()));
            messages.add(new AiChatHistoryMessage(row.getMessageUuid(), "AI",
                    row.getAssistantMessage() == null ? "" : row.getAssistantMessage(), row.getCreatedAt()));
        }
        return new AiChatHistoryResponse(conversationId, messages);
    }

    /**
     * 归一化并校验学生对话场景：与 {@code /ai/chat} 保持同一白名单，未知或内部场景直接拒绝。
     *
     * @param sceneCode 请求携带的场景编码，可为空
     * @return 场景枚举
     */
    private AiScene resolveScene(String sceneCode) {
        if (sceneCode == null || sceneCode.isBlank()) {
            return AiScene.ASSISTANT;
        }
        AiScene scene = AiScene.fromCode(sceneCode)
                .orElseThrow(() -> new BusinessException(AiErrorCode.INVALID_INPUT, "未知的 AI 场景编码"));
        if (scene != AiScene.ASSISTANT && scene != AiScene.HELP_CENTER && scene != AiScene.POETRY) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "该场景不支持学生对话入口");
        }
        return scene;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int clearHistory(long userId) {
        if (internalScopeToken == null || internalScopeToken.isBlank()) {
            log.error("未配置 internal.scope.token，无法清空对话历史，userId={}", userId);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清空对话历史，请稍后重试");
        }
        List<Session> sessions;
        try {
            sessions = sessionService.findByMetadata(properties.getMemory().getUserIdAttribute(),
                    String.valueOf(userId));
        } catch (RuntimeException failure) {
            log.warn("查询用户会话失败，userId={}，exceptionType={}", userId, failure.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清空对话历史，请稍后重试");
        }
        int cleared = 0;
        try {
            if (sessions != null) {
                for (Session session : sessions) {
                    if (session == null || session.id() == null) {
                        continue;
                    }
                    sessionService.delete(session.id());
                    cleared++;
                }
            }
            // 只清理投递账本与模型会话，绝不调用 userMemoryService.clearAll：
            // L3 长期偏好由用户在 /ai/memory 入口单独管理，账号注销才走独立的强制清理链路。
            outboxMapper.deleteByUserId(userId);
        } catch (RuntimeException failure) {
            log.warn("清理 AI 会话或投递账本失败，userId={}，exceptionType={}",
                    userId, failure.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法清空对话历史，请稍后重试");
        }
        try {
            ApiResponse<Void> response = notificationChatClient.clearAiHistory(
                    internalScopeToken, new AiCustomerHistoryPayload(userId));
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                throw new IllegalStateException("通知侧返回失败");
            }
        } catch (RuntimeException failure) {
            log.warn("通知侧 AI 展示历史清理失败，userId={}，exceptionType={}",
                    userId, failure.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "对话历史清理未完成，请稍后重试");
        }
        return cleared;
    }
}
