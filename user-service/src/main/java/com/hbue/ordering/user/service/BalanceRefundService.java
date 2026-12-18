package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.api.dto.BalanceRefundCommand;

/**
 * 仅退回已经发生的余额扣款；同一退款号不重复入账，累计不超过原扣款。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface BalanceRefundService extends IService<UserDO> {
    String refund(Long userId, BalanceRefundCommand command);
}
