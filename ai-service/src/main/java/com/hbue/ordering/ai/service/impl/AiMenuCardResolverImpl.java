package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiMenuCard;
import com.hbue.ordering.ai.service.AiMenuCardResolver;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.searchclient.ProductSearchSourceClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 使用商品服务的可检索快照核实卡片。空列表表示商品或所属档口、餐厅已不可售，
 * 服务异常时无法确认状态，丢弃该条以保证正文仍可正常返回。
 */
@Service
public class AiMenuCardResolverImpl implements AiMenuCardResolver {
    private static final Logger log = LoggerFactory.getLogger(AiMenuCardResolverImpl.class);
    /** 商品服务的内部调用客户端。 */
    private final ProductSearchSourceClient productSource;
    /** 服务间调用令牌，仅用于请求头，不写入响应或日志。 */
    private final String internalToken;

    /**
     * 创建实时回查器。
     * @param productSource 商品当前可检索数据客户端
     * @param internalToken 服务间共享令牌
     */
    public AiMenuCardResolverImpl(ProductSearchSourceClient productSource,
                                  @Value("${internal.scope.token:}") String internalToken) {
        this.productSource = productSource;
        this.internalToken = internalToken;
    }

    /** 每条独立回查，过期价格和名称由商品服务的当前值覆盖。 */
    @Override
    public List<AiMenuCard> resolve(List<AiMenuCard> candidates) {
        if (candidates == null || candidates.isEmpty() || internalToken == null || internalToken.isBlank()) {
            return List.of();
        }
        List<AiMenuCard> result = new ArrayList<>(candidates.size());
        for (AiMenuCard candidate : candidates) {
            if (candidate == null || candidate.windowId() == null || candidate.windowId() <= 0
                    || candidate.productId() == null || candidate.productId() <= 0) {
                continue;
            }
            try {
                var response = productSource.loadProductDocument(internalToken, candidate.windowId(), candidate.productId());
                // 只有明确成功且返回唯一商品时才展示，避免把过期向量当作可售依据。
                if (response == null || !"COMMON_000".equals(response.getCode())
                        || response.getData() == null || response.getData().size() != 1) {
                    continue;
                }
                ProductSearchDocument product = response.getData().getFirst();
                if (product == null || !Objects.equals(product.productId(), candidate.productId())
                        || !Objects.equals(product.windowId(), candidate.windowId())) {
                    continue;
                }
                result.add(new AiMenuCard(product.productId(), product.windowId(), product.restaurantId(),
                        product.productName(), product.windowName(), product.restaurantName(),
                        product.price(), product.imageUrl(), candidate.description()));
            } catch (RuntimeException exception) {
                // 单条回查失败仅影响该卡片，不记录令牌，也不抛出影响回答。
                log.warn("菜品卡片回查失败，windowId={}，productId={}，异常类型={}",
                        candidate.windowId(), candidate.productId(), exception.getClass().getSimpleName());
            }
        }
        return List.copyOf(result);
    }
}
