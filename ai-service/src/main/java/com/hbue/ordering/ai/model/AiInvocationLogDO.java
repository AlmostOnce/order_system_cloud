package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 模型调用审计行，对应 {@code ai_db.ai_invocation_log}。
 *
 * <p>每次真正发起的模型调用写一行：成功记录 token 与耗时，失败记录错误码与耗时。
 * 被配额、场景开关或参数校验在调用前拒绝的请求不会写在这里，也不会产生模型费用。</p>
 *
 * <p>刻意不保存 Prompt 正文、用户原始输入和模型回答：这些内容可能包含隐私或业务
 * 敏感信息，本表只承担成本归集、容量分析和故障定位。需要复盘的交互内容应由后续
 * 对话通道按自身的留存策略保存，不能靠这张审计表兜底。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
@TableName("ai_invocation_log")
public class AiInvocationLogDO {

    /**
     * 数据库自增主键。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 内部用户编号，用于配额归集与成本分析；不保存公开 UUID 以外的账号隐私字段。
     */
    private Long userId;

    /**
     * 请求串联标识，取自 common-web 写入 MDC 的 requestId。
     */
    private String requestId;

    /**
     * 链路追踪标识，来自 MDC 的 traceId；当前运行环境未写入时为空。
     */
    private String traceId;

    /**
     * 场景编码。
     */
    private String sceneCode;

    /**
     * 实际生效的模型提供方标识：ollama / dashscope / openai。
     */
    private String provider;

    /**
     * 实际模型名称；模型未返回元数据时使用配置解析出的模型名。
     */
    private String model;

    /**
     * Prompt 版本号；调用前的 Prompt 解析失败时不写调用日志，因此正常调用非空。
     */
    private Integer promptVersion;

    /**
     * 输入 token 数；模型未返回用量时为空或 0。
     */
    private Integer inputTokens;

    /**
     * 输出 token 数；模型未返回用量时为空或 0。
     */
    private Integer outputTokens;

    /**
     * 输入与输出 token 合计，用于配额记账。
     */
    private Integer totalTokens;

    /**
     * 模型调用耗时（毫秒），从发起 ChatClient 调用到拿到响应或失败为止。
     */
    private Long durationMs;

    /**
     * 调用结果：SUCCESS 成功、FAILED 失败。
     */
    private String status;

    /**
     * 失败时的业务错误码；成功时为空。
     */
    private String errorCode;

    /**
     * 记录写入时间，由数据库默认值写入。
     */
    private LocalDateTime createdAt;
}
