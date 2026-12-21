package com.hbue.ordering.ai.support;

import java.util.Optional;

/**
 * AI 场景编码。
 *
 * <p>场景编码同时作为 {@code ai_scene_config.scene_code} 与 Prompt 模板的 {@code code}，
 * 业务入口和服务端配置使用同一个值，避免出现「开关配了一个名字、Prompt 用了另一个
 * 名字」导致运行时明明启用了却取不到模板的问题。当前 P0-1 只提供智能点餐助手的
 * 单轮对话基础链路，其它设计场景在对应业务接口落地时再登记。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public enum AiScene {

    /**
     * 智能点餐助手。当前仅支持无工具的单轮基础对话，工具调用与多轮记忆尚未接入。
     */
    ASSISTANT("assistant", "智能点餐助手"),

    /** 帮助中心规则问答，服务端先检索知识文档。 */
    HELP_CENTER("help_center", "帮助中心");

    /**
     * 稳定场景编码，写入数据库与调用日志。
     */
    private final String code;

    /**
     * 中文显示名，仅用于日志与文档。
     */
    private final String label;

    /**
     * 创建场景枚举。
     *
     * @param code  稳定场景编码
     * @param label 中文显示名
     */
    AiScene(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 获取稳定场景编码。
     *
     * @return 场景编码
     */
    public String getCode() {
        return code;
    }

    /**
     * 获取中文显示名。
     *
     * @return 显示名
     */
    public String getLabel() {
        return label;
    }

    /**
     * 按稳定编码查找场景。
     *
     * <p>编码比较忽略大小写并去除首尾空白，但数据库与审计仍写入枚举中的稳定小写值，
     * 避免同一场景出现多种大小写形态。未知编码返回空，由调用方决定按输入错误拒绝，
     * 而不是静默回退到助手场景——静默回退会让配置错误以「额度被扣在别的场景」的
     * 形式出现，难以排查。</p>
     *
     * @param code 场景编码，可为空
     * @return 匹配的场景；未知或空值返回空
     */
    public static Optional<AiScene> fromCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        String normalized = code.trim();
        for (AiScene scene : values()) {
            if (scene.code.equalsIgnoreCase(normalized)) {
                return Optional.of(scene);
            }
        }
        return Optional.empty();
    }
}
