package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Prompt 模板行，对应 {@code ai_db.ai_prompt_template}。
 *
 * <p>同一 {@link #code} 可以存在多个版本；调用时只取状态为 {@code ACTIVE} 且版本号
 * 最大的一行，版本号写入调用日志，便于回答复盘与回滚。表上唯一键约束
 * {@code (code, version)} 防止同一版本重复插入。</p>
 *
 * <p>模板正文只保存系统指令，不保存用户输入、模型回答或任何密钥；用户输入在运行时
 * 由输入防护组件包装后单独作为 UserMessage 传入。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
@TableName("ai_prompt_template")
public class AiPromptTemplateDO {

    /**
     * 数据库自增主键，只用于内部存储。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * Prompt 编码，当前与场景编码相同（如 assistant）。
     */
    private String code;

    /**
     * 版本号，同一 code 下递增；数字越大表示越新。
     */
    private Integer version;

    /**
     * 系统提示词正文。
     */
    private String content;

    /**
     * 状态：DRAFT 草稿、ACTIVE 启用、ARCHIVED 归档。当前只读取 ACTIVE。
     */
    private String status;

    /**
     * 版本变更说明，便于追溯为什么调整 Prompt。
     */
    private String remark;

    /**
     * 创建时间，由数据库默认值写入。
     */
    private LocalDateTime createdAt;

    /**
     * 最近更新时间，由数据库 ON UPDATE 自动刷新。
     */
    private LocalDateTime updatedAt;
}
