package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.dto.request.AdminBroadcastRequest;
import com.hbue.ordering.user.vo.AdminBroadcastResultVO;

/**
 * 系统管理员群发站内信业务入口。
 *
 * <p>负责把管理端的收件人描述（按角色或指定账号）解析成本地用户编号，再分片交给
 * 通知服务写入。角色门禁在控制器，收件人存在性与注销状态在这里判断，通知服务不
 * 接触账号目录。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public interface AdminNotificationBroadcastService extends IService<UserDO> {

    /**
     * 群发站内信。
     *
     * @param request 批次、收件人范围与正文
     * @return 收件人数与投递统计
     */
    AdminBroadcastResultVO broadcast(AdminBroadcastRequest request);
}
