package com.hbue.ordering.ai.service;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

/**
 * 对话模型调用网关：降级链、瞬时失败重试与熔断的统一入口。
 *
 * <p>降级链按配置顺序排列，第一个是主模型，之后是可选的备用模型。每次请求只会在
 * <b>调用前</b>依据熔断状态决定从哪一跳开始，不会把同一请求串行打向所有模型来碰运气；
 * 每一跳都受总时长预算约束，前跳到失败后只有在预算允许时才继续下一跳。</p>
 *
 * <p><b>审计口径</b>：每一次真实调用尝试都写一条失败审计，成功由对话服务在拿到回答后
 * 写一条成功审计；所有跳都在调用前被熔断跳过时，补一条降级失败审计，保证请求失败在
 * 审计表里有落点。成功结果返回实际生效的提供方与模型，调用方不再从配置推断。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
public interface AiChatGateway {

    /**
     * 按降级链执行一次对话模型调用（不带工具）。
     *
     * <p>保留给会话压缩等不需要工具的内部调用，实现上等价于传入空的工具列表。</p>
     *
     * @param messages 已装配好的系统指令、历史与本轮输入
     * @param context  审计上下文：用户、场景与 Prompt 版本
     * @return 模型响应及实际生效的提供方与模型
     */
    default Result call(List<Message> messages, CallContext context) {
        return call(messages, context, List.of());
    }

    /**
     * 按降级链执行一次对话模型调用，可携带只读工具。
     *
     * <p>工具列表属于当前请求：由对话服务按登录用户构造并传入。网关只在单跳内执行
     * 工具调用循环（模型请求工具 → 执行工具 → 把结果回传模型），循环轮次受工具
     * 调用上限约束；每次模型调用的 token 用量由框架聚合到最终响应的元数据中。</p>
     *
     * @param messages      已装配好的系统指令、历史与本轮输入
     * @param context       审计上下文：用户、场景与 Prompt 版本
     * @param toolCallbacks 本轮允许模型调用的工具回调，可为空
     * @return 模型响应及实际生效的提供方与模型
     * @throws com.hbue.ordering.common.core.exception.BusinessException
     *         整条链没有可用模型或全部调用失败时抛出降级错误码
     */
    Result call(List<Message> messages, CallContext context, List<ToolCallback> toolCallbacks);

    /**
     * 流式调用模型并逐段交付正文，结束后返回聚合响应供配额结算与审计。
     *
     * @param messages 本轮上下文
     * @param context 调用审计上下文
     * @param tools 本轮只读工具
     * @param onText 正文增量接收器，发送失败时抛出异常以终止调用
     * @return 完整响应及实际提供方
     */
    default Result stream(List<Message> messages, CallContext context, List<ToolCallback> tools,
                          java.util.function.Consumer<String> onText) {
        throw new UnsupportedOperationException("当前网关不支持流式调用");
    }

    /**
     * 降级链中的一跳：一个提供方、一个模型与对应的调用实现。
     *
     * @param provider  提供方标识，用于熔断计数、审计与指标
     * @param model     模型名，用于审计与指标
     * @param chatModel Spring AI 对话模型
     */
    record Hop(String provider, String model, ChatModel chatModel) {
    }

    /**
     * 一次网关调用的审计上下文。
     *
     * <p>{@code timeoutMs} 是场景级总时长预算覆盖值：为空或非正数时沿用
     * {@code ai.resilience.total-timeout-ms}。{@code thinkingEnabled} 来自
     * {@code ai_scene_config.thinking_enabled}，为 true 且已装配思考模型时，网关先把
     * DashScope 推理跳放在降级链首位，失败再回落主/备模型；为 false 时完全不触碰思考端点。
     * 保留三参与四参构造供既有调用方使用，默认不开启思考。</p>
     *
     * @param userId          内部用户编号
     * @param sceneCode       场景编码
     * @param promptVersion   使用的 Prompt 版本，可为空
     * @param timeoutMs       场景级总超时覆盖值（毫秒），可为空
     * @param thinkingEnabled 该场景是否开启思考模式
     */
    record CallContext(long userId, String sceneCode, Integer promptVersion, Integer timeoutMs,
                       boolean thinkingEnabled) {

        /**
         * 创建不覆盖总超时、不开启思考的调用上下文。
         *
         * @param userId        内部用户编号
         * @param sceneCode     场景编码
         * @param promptVersion 使用的 Prompt 版本，可为空
         */
        public CallContext(long userId, String sceneCode, Integer promptVersion) {
            this(userId, sceneCode, promptVersion, null, false);
        }

        /**
         * 创建开启/关闭思考但不额外覆盖总超时的调用上下文。
         *
         * @param userId          内部用户编号
         * @param sceneCode       场景编码
         * @param promptVersion   使用的 Prompt 版本，可为空
         * @param thinkingEnabled 该场景是否开启思考模式
         */
        public CallContext(long userId, String sceneCode, Integer promptVersion, boolean thinkingEnabled) {
            this(userId, sceneCode, promptVersion, null, thinkingEnabled);
        }

        /**
         * 创建不开启思考、仅覆盖总超时的调用上下文（供既有调用方使用）。
         *
         * @param userId        内部用户编号
         * @param sceneCode     场景编码
         * @param promptVersion 使用的 Prompt 版本，可为空
         * @param timeoutMs     场景级总超时覆盖值（毫秒），可为空
         */
        public CallContext(long userId, String sceneCode, Integer promptVersion, Integer timeoutMs) {
            this(userId, sceneCode, promptVersion, timeoutMs, false);
        }
    }

    /**
     * 网关调用结果。
     *
     * @param response 模型响应
     * @param provider 实际生效的提供方
     * @param model    实际生效的模型名
     */
    record Result(ChatResponse response, String provider, String model) {
    }
}
