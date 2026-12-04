package com.hbue.ordering.user.service;

import com.hbue.ordering.user.dto.request.AdminBroadcastRequest;
import com.hbue.ordering.user.vo.AdminBroadcastResultVO;

/**
 * 系统管理员群发站内信业务入口。
 *
 * <p>负责把管理端的收件人描述（按角色或指定账号）解析成本地用户编号，再分片交给
 * 通知服务写入。角色门禁在控制器，收件人存在性与注销状态在这里判断，通知服务不
 * 接触账号目录。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public interface AdminNotificationBroadcastService {

    /**
     * 群发站内信。
     *
     * @param request 批次、收件人范围与正文
     * @return 收件人数与投递统计
     */
    AdminBroadcastResultVO broadcast(AdminBroadcastRequest request);
}
