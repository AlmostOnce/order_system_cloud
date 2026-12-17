package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiMessageOutboxCommand;

/**
 * 展示消息投递任务服务。
 *
 * <p>模型上下文归 AI 服务自持，用户可见消息归通知服务的聊天通道，两者用同一个对话
 * 标识关联。本服务负责把一次 AI 调用转成一条投递任务，由投递器异步送到通知服务。</p>
 *
 * <p>入队失败不影响本轮回答：回答已经返回给用户，消息只是暂时不出现在消息页，
 * 后续由对账或重投补齐。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiMessageOutboxService {

    /**
     * 入队一次 AI 对话的展示投递任务。
     *
     * @param command 本轮内容与元数据
     */
    void enqueueTurn(AiMessageOutboxCommand command);
}
