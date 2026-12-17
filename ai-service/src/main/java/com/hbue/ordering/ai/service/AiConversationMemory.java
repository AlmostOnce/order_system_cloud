package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiMemoryMessage;

import java.util.List;

/**
 * 会话记忆端口。
 *
 * <p>对话编排只依赖这个接口，不直接依赖 Spring AI 的会话类型。默认实现基于 Spring AI
 * 的 Session 栈（见 {@code SpringAiSessionMemoryAdapter}）；保留端口的意义在于：会话
 * 事实源是可替换的决策（聊天通道复用 / 独立会话库），实现替换时业务代码不动。</p>
 *
 * <p>所有实现都必须遵守三条约定：</p>
 *
 * <ol>
 *   <li><b>归属校验</b>：会话标识来自客户端，必须核对会话归属用户；不属于本人的会话
 *       直接拒绝，不允许「拿到别人的会话标识就读历史」；</li>
 *   <li><b>降级不阻断</b>：存储不可用时按「无上下文」继续回答，只丢个性化，不让记忆
 *       故障影响主链路；</li>
 *   <li><b>模型视图</b>：写入的用户消息是已完成输入边界包装的文本，助手消息是原文。</li>
 * </ol>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiConversationMemory {

    /**
     * 打开或复用会话。
     *
     * @param userId             会话归属用户内部编号，来自已验证身份
     * @param sceneCode          场景编码，写入会话元数据便于排查
     * @param requestedSessionId 客户端携带的会话标识，可为空；为空时新建会话
     * @return 会话标识；会话存储不可用时返回 {@code null}，表示本轮不带上下文
     * @throws com.hbue.ordering.common.core.exception.BusinessException 会话属于他人时抛出
     */
    String openSession(long userId, String sceneCode, String requestedSessionId);

    /**
     * 装载会话历史。
     *
     * <p>返回的内容已按配置的轮数与 token 预算裁剪，可以直接拼进模型请求。系统指令
     * 不在历史中：它每次由版本化 Prompt 注入。</p>
     *
     * @param sessionId 会话标识
     * @param userId    会话归属用户内部编号
     * @return 历史条目，按时间升序；不可用时返回空列表
     */
    List<AiMemoryMessage> loadHistory(String sessionId, long userId);

    /**
     * 异步触发会话压缩。
     *
     * <p>回答生成后调用：压缩需要额外一次模型调用，必须在请求返回之后进行，否则会
     * 把摘要耗时叠加到用户等待上。实现必须保证压缩失败不影响已经生成的回答，
     * 且压缩调用不计入用户配额。</p>
     *
     * @param sessionId 会话标识
     * @param userId    会话归属用户内部编号，用于压缩调用的成本审计
     */
    void compactAsync(String sessionId, long userId);

    /**
     * 追加一轮对话。
     *
     * <p>用户消息传入的应是已完成输入边界包装的模型视图文本。写入失败只记录日志，
     * 不影响本轮回答返回。</p>
     *
     * <p>会话标识必须是本请求内 {@link #openSession} 返回并已通过归属校验的那个：
     * 追加阶段不再重复校验归属，避免同一请求内二次读取会话元数据。</p>
     *
     * @param sessionId      会话标识
     * @param userId         会话归属用户内部编号
     * @param userModelView  用户消息的模型视图文本
     * @param assistantText  助手回答原文
     */
    void appendTurn(String sessionId, long userId, String userModelView, String assistantText);
}
