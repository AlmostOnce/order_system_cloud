package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiMemoryProposalVO;

/**
 * 长期记忆提议判定服务。
 *
 * <p>负责回答一个问题：<b>用户这一轮说的话里，有没有一个值得长期记住、而且还没被记过的
 * 用餐偏好？</b>判定结果以「提议」形式随对话响应下发，由用户点击「记住」后才真正写入，
 * 模型永远不能自行写入记忆。</p>
 *
 * <p>判定分三步：</p>
 * <ol>
 *   <li><b>确定性闸门</b>：用户消息里没有偏好表达词就直接判定「无提议」，不发起模型调用，
 *       避免每一轮对话都多花一次模型成本；</li>
 *   <li><b>结构化判定</b>：命中闸门后由模型在严格输出格式约束下给出一句话偏好，
 *       服务端只提取 JSON 中的 {@code proposal} 字段，不解析、不猜测自由文本；</li>
 *   <li><b>服务端复核</b>：长度、敏感信息、易变业务事实、账号身份信息与「是否已存在」
 *       全部由服务端判定，任一不通过即视为无提议。</li>
 * </ol>
 *
 * <p><b>失败即无提议</b>：判定链路上的任何异常都返回空提议，绝不影响本轮对话回答的
 * 返回。提议是加分项，不能因为它把主链路拖垮。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public interface AiMemoryProposalService {

    /**
     * 判定本轮对话是否应产生一条待确认的长期记忆提议。
     *
     * @param userId         当前登录用户内部编号
     * @param conversationId 当前会话标识，用于「同一会话最多一条」的判定
     * @param sceneCode      本轮对话的场景编码；非助手场景一律不提议
     * @param userMessage    用户本轮消息原文（已过输入防护）
     * @return 待确认的提议；没有可提议内容或判定失败时返回 {@code null}
     */
    AiMemoryProposalVO evaluate(long userId, String conversationId, String sceneCode, String userMessage);
}
