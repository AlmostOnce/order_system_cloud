package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiMemoryMessage;
import com.hbue.ordering.ai.service.AiConversationMemory;
import com.hbue.ordering.ai.service.AiSessionCompactor;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAlreadyExistsException;
import org.springframework.ai.session.SessionService;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 Spring AI Session 栈的会话记忆实现。
 *
 * <p>会话表建在 {@code ai_db}，是模型上下文的事实源；用户可见消息仍写通知侧的聊天
 * 通道，两侧用同一个会话 UUID 关联（映射规则见记忆方案文档 §4.6）。</p>
 *
 * <p>本实现刻意不使用官方 Advisor 的自动装载，而是直接使用 {@link SessionService}：
 * 一来需要控制历史裁剪与系统指令注入顺序，二来官方 Advisor 注入历史时不会应用本项目
 * 的输入边界包装，历史上伪造的标签可能闭合边界。改为自行装载后，用户消息在写入会话
 * 前就完成包装，历史原样入模即可保持边界成立。</p>
 *
 * <p>降级策略：会话存储不可用时按「无上下文」继续回答，只损失个性化，不影响主链路；
 * 但会话归属校验失败属于越权，必须抛出而不是降级。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Component
public class SpringAiSessionMemoryAdapter implements AiConversationMemory {

    /**
     * 日志对象。只记录会话标识、结果数量与异常类型，不记录对话正文。
     */
    private static final Logger log = LoggerFactory.getLogger(SpringAiSessionMemoryAdapter.class);

    /**
     * 会话元数据里的场景编码键，便于按场景排查会话。
     */
    private static final String METADATA_SCENE = "scene";

    /**
     * 估算 token 时使用的字符比例。本地小模型的 tokenizer 不稳定，用「字符数 ÷ 1.8」
     * 近似即可，误差由 token 预算的余量吸收。
     */
    private static final double CHARS_PER_TOKEN = 1.8;

    /**
     * 会话服务，负责会话的创建、查询与事件追加。
     */
    private final SessionService sessionService;

    /**
     * 业务参数配置，提供记忆开关、轮数上限、token 预算与归属属性名。
     */
    private final AiProperties properties;

    /**
     * 会话压缩器，负责超预算时的摘要压缩与失败状态跟踪。
     */
    private final AiSessionCompactor compactor;

    /**
     * 创建会话记忆实现。
     *
     * @param sessionService 会话服务
     * @param properties     业务参数配置
     * @param compactor      会话压缩器
     */
    public SpringAiSessionMemoryAdapter(SessionService sessionService,
                                        AiProperties properties,
                                        AiSessionCompactor compactor) {
        this.sessionService = sessionService;
        this.properties = properties;
        this.compactor = compactor;
    }

    /**
     * 打开或复用会话。
     *
     * <p>客户端带来的会话标识一律先查归属再复用：会话属于他人时直接拒绝，避免通过
     * 猜到的会话标识读取他人历史。标识为空时新建会话。</p>
     *
     * @param userId             会话归属用户内部编号
     * @param sceneCode          场景编码
     * @param requestedSessionId 客户端携带的会话标识，可为空
     * @return 会话标识；存储不可用时返回 {@code null}
     */
    @Override
    public String openSession(long userId, String sceneCode, String requestedSessionId) {
        if (!properties.getMemory().isEnabled()) {
            return null;
        }
        String sessionId = requestedSessionId == null || requestedSessionId.isBlank()
                ? UUID.randomUUID().toString()
                : requestedSessionId.trim();
        try {
            Session existing = sessionService.findById(sessionId);
            if (existing != null) {
                verifyOwner(existing, userId);
                return sessionId;
            }
            try {
                sessionService.create(CreateSessionRequest.builder()
                        .id(sessionId)
                        .timeToLive(Duration.ofDays(properties.getMemory().getSessionTtlDays()))
                        .metadata(properties.getMemory().getUserIdAttribute(), String.valueOf(userId))
                        .metadata(METADATA_SCENE, sceneCode)
                        .build());
            } catch (SessionAlreadyExistsException conflict) {
                // 并发创建：另一个请求已建好同一标识，改为校验归属后复用。
                Session concurrent = sessionService.findById(sessionId);
                if (concurrent == null) {
                    throw conflict;
                }
                verifyOwner(concurrent, userId);
            }
            return sessionId;
        } catch (BusinessException denied) {
            // 越权必须外抛，不能降级成「无上下文」，否则等于放行他人会话。
            throw denied;
        } catch (RuntimeException failure) {
            log.warn("会话打开失败，本轮按无上下文处理，sessionId={}，exceptionType={}",
                    sessionId, failure.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 装载会话历史并按预算裁剪。
     *
     * <p>裁剪分两层：先按轮数只保留最近若干轮，再从最新往回累计 token，超过预算即停止，
     * 更早的消息连同其后的旧消息一起丢弃。若最新一条自身就超出预算，则历史整体为空——
     * 此时本轮输入仍会作为独立消息进入模型，不会因历史过大而丢掉用户当前问题。</p>
     *
     * @param sessionId 会话标识
     * @param userId    会话归属用户内部编号
     * @return 历史条目，按时间升序
     */
    @Override
    public List<AiMemoryMessage> loadHistory(String sessionId, long userId) {
        if (sessionId == null || !properties.getMemory().isEnabled()) {
            return List.of();
        }
        try {
            Session session = sessionService.findById(sessionId);
            if (session == null) {
                return List.of();
            }
            verifyOwner(session, userId);
            List<Message> active = sessionService.getActiveMessages(sessionId);
            if (active == null || active.isEmpty()) {
                return List.of();
            }
            List<Message> usable = new ArrayList<>();
            for (Message message : active) {
                MessageType type = message.getMessageType();
                // 系统指令不取：每次请求都由版本化 Prompt 注入；工具消息不进上下文。
                if (type == MessageType.USER || type == MessageType.ASSISTANT) {
                    usable.add(message);
                }
            }
            List<Message> windowed = trimByTurns(usable);
            List<Message> budgeted = trimByTokenBudget(windowed);
            List<AiMemoryMessage> result = new ArrayList<>(budgeted.size());
            for (Message message : budgeted) {
                String role = message.getMessageType() == MessageType.USER
                        ? AiMemoryMessage.ROLE_USER
                        : AiMemoryMessage.ROLE_ASSISTANT;
                result.add(new AiMemoryMessage(role, message.getText()));
            }
            return result;
        } catch (BusinessException denied) {
            throw denied;
        } catch (RuntimeException failure) {
            log.warn("会话历史读取失败，本轮按无上下文处理，sessionId={}，exceptionType={}",
                    sessionId, failure.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * 追加一轮对话到会话。
     *
     * <p>用户消息传入的是已完成输入边界包装的模型视图文本；助手消息是模型原文。
     * 写入失败只记录日志：本轮回答已经生成，不能因为会话写入失败而让用户看到错误。</p>
     *
     * @param sessionId      会话标识
     * @param userId         会话归属用户内部编号
     * @param userModelView  用户消息的模型视图文本
     * @param assistantText  助手回答原文
     */
    @Override
    public void appendTurn(String sessionId, long userId, String userModelView, String assistantText) {
        if (sessionId == null || !properties.getMemory().isEnabled()) {
            return;
        }
        if (!compactor.allowHistoryWrite(sessionId)) {
            // 压缩连续失败已暂停写入：本次不入历史，助手在本会话内不再记住新内容。
            // 用户消息仍会出现在消息页，本轮回答也不受影响，只是记忆功能退化。
            log.error("会话压缩连续失败，已暂停写入历史，sessionId={}", sessionId);
            return;
        }
        try {
            sessionService.appendMessage(sessionId, new UserMessage(userModelView));
            sessionService.appendMessage(sessionId, new AssistantMessage(assistantText));
        } catch (RuntimeException failure) {
            log.warn("会话写入失败，本轮不入历史，sessionId={}，exceptionType={}",
                    sessionId, failure.getClass().getSimpleName());
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>压缩在专用线程池中异步执行，失败只记录日志：回答已经返回给用户，压缩
     * 不成功只是让更早的内容没被摘要保留，不影响本轮结果。</p>
     */
    @Override
    public void compactAsync(String sessionId, long userId) {
        if (sessionId == null || !properties.getMemory().isEnabled()) {
            return;
        }
        compactor.compactAsync(sessionId, userId);
    }

    /**
     * 校验会话归属。
     *
     * @param session 会话
     * @param userId  当前用户内部编号
     */
    private void verifyOwner(Session session, long userId) {
        Map<String, Object> metadata = session.metadata();
        Object owner = metadata == null
                ? null
                : metadata.get(properties.getMemory().getUserIdAttribute());
        if (owner == null || !String.valueOf(userId).equals(String.valueOf(owner))) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "会话不属于当前用户");
        }
    }

    /**
     * 按轮数截断历史，只保留最近若干轮。
     *
     * @param messages 已过滤的消息列表
     * @return 截断后的消息列表
     */
    private List<Message> trimByTurns(List<Message> messages) {
        int maxMessages = properties.getMemory().getContextTurns() * 2;
        if (messages.size() <= maxMessages) {
            return messages;
        }
        return new ArrayList<>(messages.subList(messages.size() - maxMessages, messages.size()));
    }

    /**
     * 按 token 预算截断历史：从最新一条往回累计，超出预算即停止，更早的消息一并丢弃。
     *
     * @param messages 消息列表
     * @return 预算内的消息列表
     */
    private List<Message> trimByTokenBudget(List<Message> messages) {
        long budget = properties.getMemory().getContextMaxTokens();
        long used = 0;
        int from = messages.size();
        for (int index = messages.size() - 1; index >= 0; index--) {
            long cost = estimateTokens(messages.get(index).getText());
            if (used + cost > budget) {
                break;
            }
            used += cost;
            from = index;
        }
        return new ArrayList<>(messages.subList(from, messages.size()));
    }

    /**
     * 估算文本的 token 数。
     *
     * <p>按 Unicode 码点计数后除以经验比例，结果至少为 1，避免空文本被当成零成本。</p>
     *
     * @param text 文本
     * @return 估算 token 数
     */
    private long estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 1L;
        }
        int chars = text.codePointCount(0, text.length());
        return Math.max(1L, (long) Math.ceil(chars / CHARS_PER_TOKEN));
    }
}
