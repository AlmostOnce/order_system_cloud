package com.hbue.ordering.ai.messaging;

/**
 * 商品目录变更事件：仅包含触发信号，不复制商品主数据。
 *
 * <p>与 {@code product-service} 发布的 {@code product-search-refresh-v1} 消息结构一致：
 * {@code version} 为事件契约版本，{@code eventId} 为幂等标识，{@code windowId} 为发生
 * 变更的档口，{@code productId} 为发生变更的菜品。消费端不回放消息里的数据，一律回查
 * 商品服务最新快照，因此字段只用于定位刷新范围。</p>
 *
 * <p>{@code productId} 为空表示窗口级变更（窗口资料、窗口启停、分类增删改、餐厅换挂），
 * 需要刷新该窗口全部菜品；非空表示单菜品变更（新增、修改、上下架、规格变更），只需
 * 刷新这一条。两类事件的共同前提是 {@code windowId} 非空，缺少窗口无法确定刷新范围。</p>
 *
 * @param version   事件契约版本，当前仅支持 1
 * @param eventId   事件唯一标识，用于日志追踪与去重排查
 * @param windowId  发生变更的档口 ID
 * @param productId 发生变更的菜品 ID；窗口级变更时为 null
 * @author order-system
 * @date 2026-12-21
 */
public record ProductSearchRefreshEvent(int version, String eventId, Long windowId, Long productId) {

    /**
     * 校验事件是否可处理。
     *
     * <p>版本不认识时直接判定无效：后续契约升级可能改变字段含义，按旧规则刷新会写错
     * 范围。窗口为空同样无效，因为两类刷新都依赖它定位数据。</p>
     *
     * @return true 表示可以按当前规则处理
     */
    public boolean valid() {
        return version == 1 && windowId != null;
    }
}
