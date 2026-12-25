package com.hbue.ordering.ai.support;

import java.util.List;
import java.util.Optional;

/**
 * AI 场景编码。
 *
 * <p>场景编码同时作为 {@code ai_scene_config.scene_code} 与 Prompt 模板的 {@code code}，
 * 业务入口和服务端配置使用同一个值，避免出现「开关配了一个名字、Prompt 用了另一个
 * 名字」导致运行时明明启用了却取不到模板的问题。</p>
 *
 * <p>每个场景除编码与显示名外，还携带两条服务端策略，调用方不得由客户端参数改变：</p>
 *
 * <ul>
 *   <li><b>知识检索方式</b>（{@link KnowledgeMode}）：不检索 / 强制检索且无依据拒答 /
 *       先检索、未命中再按通用知识回答；</li>
 *   <li><b>是否装配只读业务工具</b>：菜单、购物车、订单等工具只对点餐助手开放，
 *       帮助中心与古诗场景不查业务数据，避免无关工具污染回答。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-17
 */
public enum AiScene {

    /**
     * 智能点餐助手。不检索知识库，依靠 Prompt 与只读业务工具查询实时数据。
     */
    ASSISTANT("assistant", "智能点餐助手", KnowledgeMode.NONE, List.of(), true),

    /** 帮助中心规则问答，服务端先检索知识文档。 */
    HELP_CENTER("help_center", "帮助中心", KnowledgeMode.REQUIRED, List.of(), false),

    /**
     * 古诗赏析与问答。
     *
     * <p>先检索诗词与诗人小传两类知识，再按作者一致、诗作优先、同篇限块收敛；命中就把
     * 片段作为唯一事实依据并给出来处。同一诗题存在多个作者且问题没有点名作者时，直接
     * 反问作者而不调用模型，避免模型在两个版本之间串作者。未命中时允许模型按通用文学
     * 常识回答，但必须在提示词层面约束「不得杜撰诗句、篇目与作者生平」。知识库整体
     * 不可用时同样降级为常识回答，不阻断对话。</p>
     */
    POETRY("poetry", "古诗赏析", KnowledgeMode.OPTIONAL,
            List.of("tang-poetry", "tang-author"), false),

    /**
     * 搜索查询理解。只把自然语言查询解析成结构化检索意图，不回答用户问题、不检索知识库、
     * 不装配业务工具，也不写入会话记忆。
     *
     * <p>该场景由搜索服务在校验学生令牌后内部调用：模型输出被解析为 SearchIntent
     * 并按受控词表过滤，调用方在解析失败时回退到「原句关键词检索」，因此这里的失败只影响
     * 语义增强，不会中断搜索本身。</p>
     */
    SEARCH_INTENT("search_intent", "搜索查询理解", KnowledgeMode.NONE, List.of(), false),

    /**
     * 工单辅助处理：为管理端处理人生成建议分类编码与公开回复草稿。
     *
     * <p>不检索知识库、不装配业务工具、不写会话上下文与展示投递；只允许经 support-service
     * 校验了工单数据范围的内部接口调用，产物落草稿表，绝不直接回复学生或修改工单分类。
     * 不对 {@code /ai/chat} 学生对话入口开放（该入口有独立的场景白名单）。</p>
     */
    TICKET_ASSIST("ticket_assist", "工单辅助处理", KnowledgeMode.NONE, List.of(), false);

    /**
     * 场景与知识库的关系。
     */
    public enum KnowledgeMode {

        /**
         * 不检索知识库，模型只依据 Prompt 与工具结果回答。
         */
        NONE,

        /**
         * 强制检索：知识库不可用时直接失败，检索为空时固定拒答，绝不调用模型编造。
         */
        REQUIRED,

        /**
         * 可选检索：先检索并优先引用检索结果；未命中或检索不可用时降级为通用回答。
         */
        OPTIONAL
    }

    /**
     * 稳定场景编码，写入数据库与调用日志。
     */
    private final String code;

    /**
     * 中文显示名，仅用于日志与文档。
     */
    private final String label;

    /**
     * 知识检索方式；决定调用模型前是否检索以及检索失败/为空时的行为。
     */
    private final KnowledgeMode knowledgeMode;

    /**
     * 检索限定的知识分类编码；为空表示不限分类（按检索方式决定是否检索）。
     *
     * <p>分类编码与 {@code ai_knowledge_document.category} 一致，来源于知识库分类白名单，
     * 不在本枚举里维护展示名，避免与服务端配置出现两份分类清单。</p>
     */
    private final List<String> knowledgeCategories;

    /**
     * 是否装配只读业务工具；只有需要查询菜单、购物车、订单等实时数据的场景才为真。
     */
    private final boolean businessToolsEnabled;

    /**
     * 创建场景枚举。
     *
     * @param code                  稳定场景编码
     * @param label                 中文显示名
     * @param knowledgeMode         知识检索方式
     * @param knowledgeCategories   检索限定的分类编码，空列表表示不限分类
     * @param businessToolsEnabled  是否装配只读业务工具
     */
    AiScene(String code, String label, KnowledgeMode knowledgeMode,
            List<String> knowledgeCategories, boolean businessToolsEnabled) {
        this.code = code;
        this.label = label;
        this.knowledgeMode = knowledgeMode;
        // 分类编码会进入向量检索过滤条件，统一去空白并做不可变拷贝，防止调用方修改枚举状态。
        this.knowledgeCategories = List.copyOf(knowledgeCategories);
        this.businessToolsEnabled = businessToolsEnabled;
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
     * 获取知识检索方式。
     *
     * @return 检索方式，不为空
     */
    public KnowledgeMode getKnowledgeMode() {
        return knowledgeMode;
    }

    /**
     * 获取检索限定的知识分类编码。
     *
     * @return 不可变分类列表；空列表表示不限分类
     */
    public List<String> getKnowledgeCategories() {
        return knowledgeCategories;
    }

    /**
     * 判断本场景是否装配只读业务工具。
     *
     * @return 需要业务工具时为真
     */
    public boolean isBusinessToolsEnabled() {
        return businessToolsEnabled;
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
