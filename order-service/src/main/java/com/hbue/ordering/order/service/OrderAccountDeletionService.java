package com.hbue.ordering.order.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.vo.AccountDeletionBlockersVO;

/**
 * 账号注销的订单侧阻断查询。
 *
 * <p>只读统计未完成订单与处理中退款数量，供用户服务在资格校验和到期复核时调用；
 * 本服务不修改任何订单或退款状态。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface OrderAccountDeletionService extends IService<OrderDO> {

    /**
     * 查询学生在订单侧是否存在阻断注销的数据。
     *
     * @param customerId 学生内部用户编号
     * @return 阻断统计
     */
    AccountDeletionBlockersVO blockers(Long customerId);
}
