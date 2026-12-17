package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 展示消息投递行，对应 {@code ai_db.ai_message_outbox}。
 *
 * <p>一行代表一次 AI 调用的展示投递任务：用户提问与模型回答成对存在，保证会话内
 * 消息顺序不被拆散。本表是「会话已生成」与「用户可见消息已落库」之间的解耦层——
 * 模型回答返回后立即入队，由投递任务异步送到通知服务；通知服务不可用时任务只是
 * 排队等待补投，不影响回答已经返回给用户。</p>
 *
 * <p>投递状态由三个字段共同表达：{@code deliveredAt} 为空表示尚未投递成功；
 * {@code attempts} 记录已尝试次数，达到配置上限后不再被扫描（视为死信，需人工排查）；
 * {@code nextAttemptAt} 决定下次重投时间，实现退避重试。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
@TableName("ai_message_outbox")
public class AiMessageOutboxDO {

    /**
     * 数据库自增主键，同时是投递顺序的依据：同一会话内按主键升序投递，保证消息顺序。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 投递事件 UUID，幂等键。重试与重复入队都使用同一个值。
     */
    private String eventUuid;

    /**
     * 对话标识（AI 侧会话标识），也是请求创建展示会话时使用的期望标识。
     */
    private String conversationId;

    /**
     * 会话归属用户内部编号，通知侧据此校验归属与可见范围。
     */
    private Long userId;

    /**
     * 用户提问的消息 UUID，通知侧按此去重。
     */
    private String userMessageUuid;

    /**
     * 模型回答的消息 UUID，通知侧按此去重。
     */
    private String messageUuid;

    /**
     * 用户提问正文（人视图，已做手机号脱敏），展示用。
     */
    private String userMessage;

    /**
     * 模型回答正文，展示用。
     */
    private String assistantMessage;

    /**
     * AI 场景编码。
     */
    private String aiScene;

    /**
     * 产生回答的模型名，供成本排查。
     */
    private String aiModel;

    /**
     * 入模 token 数。
     */
    private Integer inputTokens;

    /**
     * 产出 token 数。
     */
    private Integer outputTokens;

    /**
     * 已尝试投递次数。
     */
    private Integer attempts;

    /**
     * 下次投递时间，退避重试时由投递任务推进。
     */
    private LocalDateTime nextAttemptAt;

    /**
     * 投递成功时间；为空表示尚未投递成功。
     */
    private LocalDateTime deliveredAt;

    /**
     * 最近一次失败原因摘要，只记录异常类型或业务码，不记录正文。
     */
    private String lastError;

    /**
     * 创建时间。
     */
    private LocalDateTime createdAt;

    /**
     * 更新时间。
     */
    private LocalDateTime updatedAt;
}
