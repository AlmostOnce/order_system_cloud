package com.hbue.ordering.product.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;

import java.util.List;

/**
 * 商品服务提供给搜索服务的可售菜品快照。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface ProductSearchSourceService extends IService<ProductDO> {
    /**
     * 返回可检索窗口的 ID。
     */
    List<Long> searchableWindowIds();

    /**
     * 返回一个窗口当前可售的菜品快照。
     */
    List<ProductSearchDocument> documents(Long windowId);

    /**
     * 返回单个可售菜品；无结果表示应从索引中移除。
     */
    List<ProductSearchDocument> document(Long windowId, Long productId);
}
