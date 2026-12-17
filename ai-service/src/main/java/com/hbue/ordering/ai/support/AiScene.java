package com.hbue.ordering.ai.support;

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
    ASSISTANT("assistant", "智能点餐助手");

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
}
