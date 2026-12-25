package com.hbue.ordering.ai.service;

/**
 * L2 用户画像摘要服务。
 *
 * <p>只从用户真实业务订单派生窗口、口味、价格带等低敏偏好，写入画像快照表并按 TTL 失效；
 * 任何存储或下游读取失败都静默降级为空画像，绝不影响点餐对话主链路。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface AiUserProfileService {

    /**
     * 获取当前用户可用于入模的画像摘要（限长纯文本，不含手机号、订单号、user_id）。
     * 优先返回未过期的落库快照；过期或缺失时基于透传的用户令牌实时重算并回填。
     *
     * @param userId        当前登录用户内部编号（来自已验证 JWT，不由模型传入）
     * @param authorization 当前请求的用户 Bearer Token 原文，用于向 order-service 证明本人身份
     * @return 画像摘要；功能关闭、冷启动、过期清理中或读取失败时返回空字符串
     */
    String resolveProfileSummary(long userId, String authorization);

    /**
     * 删除指定用户画像（账号注销清理或主动重置画像时调用）。
     *
     * @param userId 用户内部编号
     */
    void deleteProfile(long userId);

    /**
     * 清理数据库中已过期的画像行（由定时任务驱动，多实例通过调度租约只跑一次）。
     *
     * @return 本次清理删除的总行数；发生数据库异常时返回已清理行数并记录日志
     */
    int cleanupExpired();
}
