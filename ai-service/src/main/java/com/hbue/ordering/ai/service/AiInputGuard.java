package com.hbue.ordering.ai.service;

import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * 模型输入防护服务。
 *
 * <p>负责长度校验、手机号脱敏与 Prompt 注入边界包装。长度限制在调用模型前执行，
 * 避免超长输入把上下文窗口和 token 成本放大；手机号掩码只处理中国大陆手机号，
 * 保留前后各三位，方便必要时人工核对尾号但不把完整号码发给外部模型。它不替代
 * 数据库或业务接口的权限校验，敏感数据的最小化仍由上游业务方在组装上下文时负责。</p>
 *
 * <p>Prompt 注入无法靠一句提示词彻底解决，因此实现层做两层可验证的边界：用户输入
 * 统一包在 {@code <user_input>} 标签内并转义伪造标签，系统指令末尾固定追加安全说明。
 * 真正的越权防护仍依赖服务端参数校验与工具侧权限判断，不能依赖模型自觉遵守。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiInputGuard {

    /**
     * 校验并清洗用户输入。
     *
     * @param rawInput 客户端原始输入
     * @return 校验并脱敏后的输入
     * @throws BusinessException 输入为空时抛 {@code AI_400_01}，超过长度上限时抛 {@code AI_400_02}
     */
    String prepare(String rawInput);

    /**
     * 按调用方给定的业务上限校验并清洗文本。
     *
     * <p>用于工单描述、相似参考拼装等多段业务文本入模前的清洗：这类文本天然比单条聊天
     * 消息长，上限由服务端场景参数指定，仍执行非空校验、码点计数与手机号掩码。</p>
     *
     * @param rawInput 原始文本
     * @param maxChars 本场景允许的最大 Unicode 码点数（必须为正数）
     * @return 清洗后的文本
     */
    String prepare(String rawInput, int maxChars);

    /**
     * 把用户输入包装成系统提示词约定的数据边界。
     *
     * @param preparedInput 已经由 {@link #prepare(String)} 处理过的输入
     * @return 带边界的用户消息正文
     */
    String wrapForModel(String preparedInput);

    /**
     * 生成最终的系统指令。
     *
     * @param basePrompt 数据库中启用的 Prompt 正文
     * @return 追加了固定安全说明的系统指令
     */
    String systemPrompt(String basePrompt);
}
