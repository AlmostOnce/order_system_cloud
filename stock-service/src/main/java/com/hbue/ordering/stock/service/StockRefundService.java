package com.hbue.ordering.stock.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.stock.model.StockDO;
import com.hbue.ordering.stock.api.dto.StockRefundRequest;

/**
 * 关联原扣减的部分回补，不允许累计数量超过扣减数量。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface StockRefundService extends IService<StockDO> {
    String restore(StockRefundRequest command);
}
