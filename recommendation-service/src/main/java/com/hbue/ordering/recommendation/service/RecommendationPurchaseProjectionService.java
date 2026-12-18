package com.hbue.ordering.recommendation.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.recommendation.model.RecommendationOrderSnapshotDO;
import com.hbue.ordering.order.api.recommendation.RecommendationPurchaseSnapshotEvent;

/**
 * 将订单支付和成功退款后的完整源版本快照幂等投影到推荐库。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface RecommendationPurchaseProjectionService extends IService<RecommendationOrderSnapshotDO> {
    /**
     * 只接受有效的更新订单版本，并在一个本地事务内替换订单头及全部明细。
     *
     * @param event 支付成功或成功退款后生成的订单当前全量快照，含逐itemId退款与规格事实
     */
    void apply(RecommendationPurchaseSnapshotEvent event);
}
