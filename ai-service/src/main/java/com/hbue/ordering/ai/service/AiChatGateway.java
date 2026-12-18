package com.hbue.ordering.ai.service;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;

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
     * 按降级链执行一次对话模型调用。
     *
     * @param messages 已装配好的系统指令、历史与本轮输入
     * @param context  审计上下文：用户、场景与 Prompt 版本
     * @return 模型响应及实际生效的提供方与模型
     * @throws com.hbue.ordering.common.core.exception.BusinessException
     *         整条链没有可用模型或全部调用失败时抛出降级错误码
     */
    Result call(List<Message> messages, CallContext context);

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
     * @param userId        内部用户编号
     * @param sceneCode     场景编码
     * @param promptVersion 使用的 Prompt 版本，可为空
     */
    record CallContext(long userId, String sceneCode, Integer promptVersion) {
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
