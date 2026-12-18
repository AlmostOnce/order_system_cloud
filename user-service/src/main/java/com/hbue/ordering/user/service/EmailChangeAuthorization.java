package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;

/**
 * 当前用户邮箱变更前的短时密码验证凭据。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface EmailChangeAuthorization extends IService<UserDO> {
    String authorize(Long userId, String loginPassword);

    void verify(Long userId, String authorizationToken);

    void consume(Long userId, String authorizationToken);
}
