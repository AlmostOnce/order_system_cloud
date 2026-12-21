package com.hbue.ordering.ai.service;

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
    List<ToolCallback> toolCallbacks(long userId, String sceneCode, String authorization);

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
