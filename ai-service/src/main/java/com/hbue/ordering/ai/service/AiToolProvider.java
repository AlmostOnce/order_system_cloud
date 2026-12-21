package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.support.AiReplyCards;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

/**
 * 对话请求的只读业务工具装配器。
 *
 * <p>每次对话请求创建一个请求级工具集：工具绑定当前用户编号与原始访问令牌，
 * 调用下游时原样透传 {@code Authorization}，模型无法指定用户身份。返回值始终非空，
 * 工具关闭或缺少身份时返回空列表。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
public interface AiToolProvider {

    /**
     * 构造当前请求可用的只读工具回调。
     *
     * @param userId        当前登录用户内部编号（用于审计）
     * @param sceneCode     AI 场景编码（用于审计）
     * @param authorization 当前请求的 {@code Authorization} 头原文（含 Bearer 前缀），可为空
     * @return 工具回调列表；工具关闭或没有可用身份时为空列表
     */
    default List<ToolCallback> toolCallbacks(long userId, String sceneCode, String authorization) {
        return toolBinding(userId, sceneCode, authorization).callbacks();
    }

    /**
     * 构造单轮工具及其共享的卡片收集器。每次调用均创建独立绑定。
     * @param userId 当前用户编号
     * @param sceneCode 场景编码
     * @param authorization 当前请求访问令牌
     * @return 非空的工具绑定
     */
    ToolBinding toolBinding(long userId, String sceneCode, String authorization);

    /**
     * 模型回调与本轮收集器。回调列表复制后不可修改，收集器仅由本轮工具写入。
     * @param callbacks 模型可用的回调
     * @param cards 本轮卡片收集器
     */
    record ToolBinding(List<ToolCallback> callbacks, AiReplyCards cards) {
        public ToolBinding {
            callbacks = callbacks == null ? List.of() : List.copyOf(callbacks);
            cards = cards == null ? new AiReplyCards() : cards;
        }
    }

    /**
     * 返回随工具启用的系统提示补充规则。
     *
     * <p>只在本次请求实际携带工具时由对话服务拼接到系统提示末尾；未配置或工具关闭时
     * 返回空字符串。</p>
     *
     * @return 系统提示补充规则，可能为空
     */
    default String systemHint() {
        return "";
    }
}
