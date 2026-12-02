package com.hbue.ordering.user.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 违规前科记录持久化对象（违规处置方案 §3.1，表 user_violation）。
 *
 * <p>处罚升级制的计数来源：管理员每执行一次「封禁头像」就写入一行，升级规则靠
 * 统计该用户 AVATAR 类型、30 天滚动窗口内的条数决定警告还是自动封号 7 天。
 * 只由系统写入（升级制逻辑），管理端不提供人工增删入口，有争议走「解封」。</p>
 *
 * @author order-system
 * @date 2026-12-02
 */
@Data
@TableName("user_violation")
public class UserViolationDO {

    /**
     * 前科记录 ID。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 违规用户内部 ID。
     */
    @TableField("user_id")
    private Long userId;

    /**
     * 违规类型，当前仅 AVATAR（违规头像）。
     *
     * <p>不同性质的违规不共用前科账本：刷单封禁与头像违规混在一起计数，
     * 会导出「因刷单被封的人解封后传张违规头像直接升格封 7 天」的错误量刑。</p>
     */
    @TableField("type")
    private String type;

    /**
     * 处置摘要（如被封的原文件键），供审计追溯。
     */
    @TableField("detail")
    private String detail;

    /**
     * 本次实际执行的处罚：WARN（首违警告）/ AUTO_BAN_7D（30 天内再犯自动封 7 天）/ NONE。
     */
    @TableField("action")
    private String action;

    /**
     * 触发处置的管理员用户 ID。
     */
    @TableField("operator_id")
    private Long operatorId;

    /**
     * 记录时间，30 天滚动窗口按该时间以服务器时钟计算。
     */
    @TableField("created_at")
    private LocalDateTime createdAt;
}
