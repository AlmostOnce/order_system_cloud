package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.dto.AiMessageOutboxCommand;
import com.hbue.ordering.ai.mapper.AiMessageOutboxMapper;
import com.hbue.ordering.ai.model.AiMessageOutboxDO;
import com.hbue.ordering.ai.service.AiMessageOutboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * 展示消息投递任务服务实现。
 *
 * <p>入队时生成三条稳定标识：投递事件标识、用户提问消息标识、模型回答消息标识。
 * 标识在本条任务的生命周期内不再变化，重投时保持一致，由通知侧按消息标识去重，
 * 因此同一条任务可以安全重投而不会在消息页产生重复内容。</p>
 *
 * <p>正文按列宽截断：投递表的用户提问列上限 1000 字符、回答列上限 2000 字符，
 * 通知侧也有同样的列宽与截断规则，两端都截断可以避免超长内容在插入时报错。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiMessageOutboxServiceImpl
        extends ServiceImpl<AiMessageOutboxMapper, AiMessageOutboxDO>
        implements AiMessageOutboxService {

    /**
     * 日志对象。只记录标识与异常类型，不记录对话正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiMessageOutboxServiceImpl.class);

    /**
     * 投递表的用户提问列宽上限（字符）。
     */
    private static final int USER_MESSAGE_MAX_CHARS = 1000;

    /**
     * 投递表的模型回答列宽上限（字符）。
     */
    private static final int ASSISTANT_MESSAGE_MAX_CHARS = 2000;

    /**
     * 投递任务数据访问。
     */
    private final AiMessageOutboxMapper outboxMapper;

    /**
     * 创建投递任务服务。
     *
     * @param outboxMapper 投递任务数据访问
     */
    public AiMessageOutboxServiceImpl(AiMessageOutboxMapper outboxMapper) {
        this.outboxMapper = outboxMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void enqueueTurn(AiMessageOutboxCommand command) {
        if (command == null || command.conversationId() == null || command.conversationId().isBlank()) {
            log.warn("投递任务缺少对话标识，已跳过入队");
            return;
        }
        AiMessageOutboxDO row = new AiMessageOutboxDO();
        row.setEventUuid(UUID.randomUUID().toString());
        row.setConversationId(command.conversationId());
        row.setUserId(command.userId());
        row.setUserMessageUuid(UUID.randomUUID().toString());
        row.setMessageUuid(UUID.randomUUID().toString());
        row.setUserMessage(truncate(command.userMessage(), USER_MESSAGE_MAX_CHARS));
        row.setAssistantMessage(truncate(command.assistantMessage(), ASSISTANT_MESSAGE_MAX_CHARS));
        row.setAiScene(command.scene() == null ? "" : command.scene());
        row.setAiModel(command.model() == null ? "" : command.model());
        row.setInputTokens(command.inputTokens());
        row.setOutputTokens(command.outputTokens());
        try {
            outboxMapper.insert(row);
        } catch (RuntimeException failure) {
            // 入队失败只记日志：本轮回答已经返回，不能因为展示侧消息排队失败而让用户看到错误。
            log.warn("展示消息投递任务入队失败，本轮不落消息页，conversationId={}，exceptionType={}",
                    command.conversationId(), failure.getClass().getSimpleName());
        }
    }

    /**
     * 按 Unicode 码点截断正文到列宽上限，避免超长内容导致插入失败。
     *
     * @param text     原文
     * @param maxChars 最大字符数
     * @return 截断后的正文
     */
    private String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        int chars = text.codePointCount(0, text.length());
        if (chars <= maxChars) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxChars));
    }
}
