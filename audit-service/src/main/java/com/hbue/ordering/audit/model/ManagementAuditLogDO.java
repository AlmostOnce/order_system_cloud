package com.hbue.ordering.audit.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 审计流水行，对应 {@code audit_db.management_audit_log}。
 *
 * <p>字段与表一一对应，<b>刻意不配置逻辑删除与自动填充</b>：审计只能追加，
 * 且时间以事件自带的 {@code occurredAt} 为准，不用数据库时钟，也不允许任何
 * 覆盖已有行的写法。</p>
 *
 * <p>{@code beforeState} / {@code afterState} 对应 MySQL {@code JSON} 列，按字符串
 * 原样读写：审计不做字段级检索，没必要为它们付出反序列化成本。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Data
@TableName("management_audit_log")
public class ManagementAuditLogDO {

    /**
     * 自增主键，仅用于排序与分页游标，不参与业务含义。
     */
    @TableId(type = IdType.AUTO)
    private Long auditId;

    /**
     * 事件唯一标识，同时是幂等键（表上唯一索引）。
     */
    private String eventId;

    /**
     * 同一请求的串联标识，取自上游 MDC；网关未透传时为空。
     */
    private String requestId;

    /**
     * 动作发生时间，UTC+8 会话下的本地时间。
     */
    private LocalDateTime occurredAt;

    /**
     * 产生该事件的服务名。
     */
    private String serviceName;

    /**
     * 操作者内部用户主键；匿名场景为空。
     */
    private Long actorUserId;

    /**
     * 操作者角色编码快照，无法解析时为 {@code ANONYMOUS}。
     */
    private String actorRole;

    /**
     * 动作码，如 {@code ACCOUNT_STATUS_CHANGE}。
     */
    private String action;

    /**
     * 目标类型，如 {@code USER}。
     */
    private String targetType;

    /**
     * 目标标识。
     */
    private String targetId;

    /**
     * 结果 {@code SUCCESS} / {@code FAILURE}。
     */
    private String outcome;

    /**
     * 失败时的业务错误码。
     */
    private String errorCode;

    /**
     * 变更前关键字段白名单快照，JSON 原文。
     */
    private String beforeState;

    /**
     * 变更后关键字段白名单快照，JSON 原文。
     */
    private String afterState;

    /**
     * 来源 IP。
     */
    private String clientIp;

    /**
     * 客户端标识，入库前已按列宽截断。
     */
    private String userAgent;
}
