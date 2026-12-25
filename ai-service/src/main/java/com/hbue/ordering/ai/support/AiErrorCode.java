package com.hbue.ordering.ai.support;

import com.hbue.ordering.common.core.error.ErrorCode;

/**
 * AI 服务业务错误码。
 *
 * <p>码值沿用全项目的「域_HTTP 状态_序号」格式，状态段必须与 {@link #httpStatus()}
 * 一致。AI 能力是增强层，因此这里把「场景未开启」「提示词未配置」「配额不足」和
 * 「模型不可用」拆开：调用方要决定是隐藏入口、提示稍后再试，还是直接走非 AI 路径。
 * 配额不足与场景未开启不能混成 500，否则前端无法区分「用户该等一等」与「服务坏了」。</p>
 *
 * <p>刻意不收录模型提供方的原始错误码：不同厂商语义不一致，而且可能泄露内部地址或
 * 密钥配置细节。统一收敛为 {@link #MODEL_UNAVAILABLE}，具体原因只写服务端日志与
 * {@code ai_invocation_log.error_code}。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public enum AiErrorCode implements ErrorCode {

    /**
     * 请求内容为空，或缺少必填的输入参数。
     */
    INVALID_INPUT("AI_400_01", "输入内容不能为空", 400),

    /**
     * 输入超过配置的长度上限。
     *
     * <p>与 {@link #INVALID_INPUT} 分开的原因：两者对调用方的修正动作不同，空输入要
     * 补内容，超长要删减；前端也能据此在输入框上做字数提示，而不是笼统报
     * 「输入不合法」。长度按 Unicode 码点计算，emoji 等代理对不会被算成两个字符。</p>
     */
    INPUT_TOO_LONG("AI_400_02", "输入内容超过长度限制", 400),

    /**
     * 知识文档参数不合法：标题、分类、版本号或原件键不符合台账约束。
     *
     * <p>与 {@link #INVALID_INPUT} 分开的原因：知识库管理页需要把「台账字段填错」与
     * 「提问内容为空」区分开，前者提示管理员修正表单，后者属于普通对话输入问题。</p>
     */
    KNOWLEDGE_INVALID_INPUT("AI_400_04", "知识文档参数不合法", 400),

    /**
     * 长期记忆内容不合法：包含手机号、证件号、地址、订单号、金额或指令性句式，
     * 或长度、来源、记忆类型不在白名单内。
     *
     * <p>与 {@link #INVALID_INPUT} 分开的原因：写入长期记忆的拒绝原因需要与普通对话
     * 空输入区分，前端可提示用户换一种表述而不是当成请求格式错误。</p>
     */
    MEMORY_INVALID_INPUT("AI_400_05", "该内容不能作为长期记忆保存", 400),

    /**
     * 管理端操作的 AI 配置不存在：场景行缺失或 Prompt 版本已被删除。
     */
    ADMIN_CONFIG_NOT_FOUND("AI_404_01", "AI 配置不存在或已被删除", 404),

    /**
     * 提交反馈时关联的模型调用记录不存在或已归档清理。
     */
    FEEDBACK_INVOCATION_NOT_FOUND("AI_404_02", "对应的 AI 调用记录不存在", 404),

    /**
     * 知识文档不存在或已逻辑删除；管理页应刷新列表而不是重复提交同一操作。
     */
    KNOWLEDGE_DOC_NOT_FOUND("AI_404_03", "知识文档不存在或已删除", 404),

    /**
     * 长期记忆条目不存在、已过期清理或不属于当前登录用户。
     *
     * <p>越权访问与不存在统一返回本码，不向调用方区分「不存在」与「不属于你」，
     * 避免通过删除接口探测他人记忆编号。</p>
     */
    MEMORY_NOT_FOUND("AI_404_04", "记忆不存在或已删除", 404),

    /**
     * 提交反馈的目标调用状态不允许评价（如调用本身已失败未产生回答）。
     */
    FEEDBACK_NOT_ALLOWED("AI_400_03", "仅支持对已成功的 AI 回答提交反馈", 400),

    /**
     * 管理端并发修改冲突：同一场景的 Prompt 版本号被其它请求抢先占用。
     *
     * <p>版本号由「当前最大值 + 1」生成，多实例并发创建时可能撞上唯一键
     * {@code (code, version)}。返回 409 让调用方刷新后重试，而不是把数据库异常
     * 暴露成 500。</p>
     */
    ADMIN_CONFIG_CONFLICT("AI_409_01", "AI 配置已被其它操作修改，请刷新后重试", 409),

    /**
     * 知识库索引任务正在执行，或文档版本已被并发修改。
     *
     * <p>索引会同时写 Milvus 与登记表，同一篇文档不允许并发重建；管理页收到该码时
     * 应提示稍后重试，而不是反复点击重建按钮。</p>
     */
    KNOWLEDGE_INDEX_CONFLICT("AI_409_02", "知识库索引任务正在执行，请稍后重试", 409),

    /**
     * 当前用户的每日 token 配额已用完；次日零点（配额时区）重置。
     */
    USER_QUOTA_EXCEEDED("AI_429_01", "今日 AI 使用额度已用完，请明天再试", 429),

    /**
     * 全平台当日 token 预算已用完；所有用户都暂时降级，次日零点重置。
     */
    GLOBAL_QUOTA_EXCEEDED("AI_429_02", "AI 服务今日使用额度已用完，请明天再试", 429),

    /**
     * 当前用户在某个场景下的每日 token 配额已用完；用户总量或全局预算可能仍未用满。
     * 单列场景码是为了让调用方能区分「该功能今天不能再用了」与「整个 AI 额度都没了」。
     */
    SCENE_QUOTA_EXCEEDED("AI_429_03", "该功能今日使用额度已用完，请明天再试", 429),

    /**
     * 在途模型请求超过用户级或全局并发上限；不排队，直接提示稍后再试，避免把本地
     * 单实例模型拖垮后放大全体用户的等待时间。
     */
    CONCURRENCY_LIMITED("AI_429_04", "AI 服务繁忙，请稍后再试", 429),

    /**
     * 模型调用失败、超时或返回空内容；调用方应提示稍后再试或走非 AI 路径。
     */
    MODEL_UNAVAILABLE("AI_503_01", "AI 服务暂时不可用，请稍后再试", 503),

    /**
     * 场景不存在或被 {@code ai_scene_config.enabled=0} 关闭。
     */
    SCENE_DISABLED("AI_503_02", "AI 服务当前未开启该能力", 503),

    /**
     * 场景没有状态为 ACTIVE 的 Prompt 模板，属于部署/配置缺失。
     */
    PROMPT_MISSING("AI_503_03", "AI 服务提示词尚未配置", 503),

    /**
     * Redis 配额存储不可用，无法确认成本上限；按失败关闭处理，不放行不受控的模型调用。
     */
    QUOTA_UNAVAILABLE("AI_503_04", "AI 服务额度校验暂不可用，请稍后再试", 503),

    /**
     * 向量库未启用、Milvus/embedding 调用失败或超时，语义检索无法完成；调用方应回退到关键词搜索。
     */
    VECTOR_UNAVAILABLE("AI_503_05", "AI 向量检索服务暂不可用，请稍后再试", 503),

    /**
     * 菜单向量同步失败：商品快照读取、embedding、Milvus 写入或登记表维护任一步失败。
     */
    VECTOR_SYNC_FAILED("AI_503_06", "菜单向量同步失败，请稍后再试", 503),

    /**
     * 长期记忆功能未开启或当前账号不在灰度白名单内。
     *
     * <p>白名单与未开启统一返回本码，不向调用方暴露灰度名单是否存在。</p>
     */
    MEMORY_DISABLED("AI_503_11", "AI 长期记忆功能未开启", 503),

    /**
     * 整条模型降级链最终失败：所有跳都调用失败，或在调用前被熔断全部跳过。
     *
     * <p>与 {@link #MODEL_UNAVAILABLE} 的区别在口径：单次尝试失败仍按
     * {@link #MODEL_UNAVAILABLE} 逐跳写入审计，对外只在整条链没有可用模型时返回本码。
     * 调用方处理方式相同（提示稍后再试或走非 AI 路径），但指标与排障可以区分
     * 「一次抖动」与「整条链不可用」。</p>
     */
    MODEL_DEGRADED("AI_503_07", "AI 服务繁忙，请稍后再试", 503),

    /**
     * 知识文档解析、原件拉取或向量写入失败。
     *
     * <p>与 {@link #VECTOR_UNAVAILABLE} 的区别：向量库整体不可用时检索与同步都会失败，
     * 复用 503_05；本码表示向量库可用但某篇文档的索引过程失败，失败摘要写入
     * {@code ai_knowledge_document.last_error}，可由自动重试或人工重建补偿。</p>
     */
    KNOWLEDGE_INDEX_FAILED("AI_503_08", "知识文档解析或索引失败，请稍后重试", 503),

    /**
     * 查询理解结果不可用：模型输出无法解析为 JSON，或返回内容为空。
     *
     * <p>与 {@link #MODEL_UNAVAILABLE} 分开的原因：模型调用本身成功，只是输出无法使用；
     * 搜索服务据此回退到「原句关键词检索」并继续返回结果，而不是把整条搜索判为失败。</p>
     */
    INTENT_PARSE_FAILED("AI_503_09", "查询理解结果不可用，请稍后再试", 503),

    /**
     * 工单草稿模型调用成功但输出不可解析或回复正文为空。
     *
     * <p>与 {@link #INTENT_PARSE_FAILED} 分开：面向处理人的提示文案不同，且工单草稿失败
     * 不会回退关键词检索，而是直接提示处理人稍后重试或手动回复，草稿表不落空记录。</p>
     */
    TICKET_DRAFT_PARSE_FAILED("AI_503_10", "AI 回复草稿生成结果不可用，请稍后重试", 503);

    /**
     * 对外稳定错误码。
     */
    private final String code;

    /**
     * 默认中文提示。
     */
    private final String message;

    /**
     * 对应 HTTP 状态码，必须与码值中的状态段一致。
     */
    private final int httpStatus;

    /**
     * 创建 AI 业务错误码。
     *
     * @param code       稳定错误码
     * @param message    默认中文提示
     * @param httpStatus HTTP 状态码
     */
    AiErrorCode(String code, String message, int httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    /**
     * 获取稳定错误码。
     *
     * @return 错误码字符串
     */
    @Override
    public String code() {
        return code;
    }

    /**
     * 获取默认中文提示。
     *
     * @return 错误提示
     */
    @Override
    public String message() {
        return message;
    }

    /**
     * 获取 HTTP 状态码。
     *
     * @return 状态码
     */
    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
