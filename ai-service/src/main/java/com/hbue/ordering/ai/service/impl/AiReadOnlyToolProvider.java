package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiCartReadClient;
import com.hbue.ordering.ai.client.AiCouponReadClient;
import com.hbue.ordering.ai.client.AiOrderReadClient;
import com.hbue.ordering.ai.client.AiProductReadClient;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.service.AiToolCallLogService;
import com.hbue.ordering.ai.service.AiToolProvider;
import com.hbue.ordering.ai.service.AiVectorMenuService;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import com.hbue.ordering.ai.support.AiReplyCards;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 只读业务工具装配器实现。
 *
 * <p>工具关闭或请求没有携带用户令牌时不提供任何工具：下游数据全部按用户身份返回，
 * 没有可信令牌就无法执行，宁可不给模型工具也不能在没有身份的情况下查询。</p>
 *
 * <p>每次请求新建工具对象而不是复用单例：工具持有本轮的用户编号、场景与令牌，
 * 不能跨请求共享，否则会出现身份串用。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Service
public class AiReadOnlyToolProvider implements AiToolProvider {

    /**
     * 工具配置开关与限制。
     */
    private final AiProperties properties;

    /**
     * 订单只读客户端。
     */
    private final AiOrderReadClient orderReadClient;

    /**
     * 购物车只读客户端。
     */
    private final AiCartReadClient cartReadClient;

    /**
     * 优惠券只读客户端。
     */
    private final AiCouponReadClient couponReadClient;

    /**
     * 窗口只读客户端。
     */
    private final AiProductReadClient productReadClient;

    /**
     * 菜单向量检索服务，供 searchMenu 工具复用现有语义检索。
     */
    private final AiVectorMenuService vectorMenuService;

    /** 规则与帮助文档的独立检索服务。 */
    private final AiKnowledgeSearchService knowledgeSearch;

    /**
     * 工具调用审计服务。
     */
    private final AiToolCallLogService toolCallLogService;

    /**
     * 创建只读工具装配器。
     *
     * @param properties         AI 业务配置
     * @param orderReadClient    订单只读客户端
     * @param cartReadClient     购物车只读客户端
     * @param couponReadClient   优惠券只读客户端
     * @param productReadClient  窗口只读客户端
     * @param vectorMenuService  菜单向量检索服务
     * @param knowledgeSearch    知识库检索服务
     * @param toolCallLogService 工具调用审计服务
     */
    public AiReadOnlyToolProvider(AiProperties properties,
                                  AiOrderReadClient orderReadClient,
                                  AiCartReadClient cartReadClient,
                                  AiCouponReadClient couponReadClient,
                                  AiProductReadClient productReadClient,
                                  AiVectorMenuService vectorMenuService,
                                  AiKnowledgeSearchService knowledgeSearch,
                                  AiToolCallLogService toolCallLogService) {
        this.properties = properties;
        this.orderReadClient = orderReadClient;
        this.cartReadClient = cartReadClient;
        this.couponReadClient = couponReadClient;
        this.productReadClient = productReadClient;
        this.vectorMenuService = vectorMenuService;
        this.knowledgeSearch = knowledgeSearch;
        this.toolCallLogService = toolCallLogService;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ToolBinding toolBinding(long userId, String sceneCode, String authorization) {
        // 收集器不跨请求共享，避免其他用户的菜品进入本轮回答。
        AiReplyCards cards = new AiReplyCards();
        if (!properties.getTools().isEnabled() || authorization == null || authorization.isBlank()) {
            return new ToolBinding(List.of(), cards);
        }
        AiReadOnlyTools tools = new AiReadOnlyTools(
                userId, sceneCode, authorization,
                orderReadClient, cartReadClient, couponReadClient, productReadClient,
                vectorMenuService, knowledgeSearch, toolCallLogService, cards);
        // ToolCallbacks.from 读取对象上的 @Tool 方法生成回调；工具对象只属于本轮请求。
        // 知识库尚未启用时不向模型提供该工具，其余业务工具保持可用。
        boolean knowledgeAvailable = knowledgeSearch.isAvailable();
        var callbacks = java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> knowledgeAvailable
                        || !"searchKnowledgeBase".equals(callback.getToolDefinition().name()))
                .toList();
        return new ToolBinding(callbacks, cards);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String systemHint() {
        if (!properties.getTools().isEnabled()) {
            return "";
        }
        String hint = properties.getTools().getSystemHint();
        return hint == null ? "" : hint;
    }
}
