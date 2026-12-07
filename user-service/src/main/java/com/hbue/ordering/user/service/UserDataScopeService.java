package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hbue.ordering.common.core.scope.UserScopeSnapshot;
import com.hbue.ordering.user.model.UserDataScopeDO;

import java.util.List;

/**
 * 用户数据范围业务服务。
 *
 * <p>数据范围由具备授权资格的业务角色授予，是数据范围事实的唯一来源；其他
 * 服务应通过内部契约读取，不得自行推导。角色分配不走本服务。本接口继承
 * MyBatis-Plus {@link IService}，同时提供范围快照、事务性替换及缓存失效操作。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
public interface UserDataScopeService extends IService<UserDataScopeDO> {

    /**
     * 查询指定用户持有的全部数据范围。
     *
     * @param userId 用户 ID
     * @return 数据范围列表
     */
    List<UserDataScopeDO> listByUserId(Long userId);

    /**
     * 查询指定用户的数据范围快照。
     *
     * @param userId 用户 ID
     * @return 范围快照；用户无任何范围时返回空快照
     */
    UserScopeSnapshot loadSnapshot(Long userId);

    /**
     * 反查能管理指定档口的店主与餐厅经理。
     *
     * <p>供订单服务在产生商家待办事件时确定收件人。角色与范围由本服务给出，
     * 调用方不得自行推导；参数无效时返回空列表，不影响已经发生的订单事实。</p>
     *
     * @param windowId     档口 ID
     * @param restaurantId 档口所属餐厅 ID
     * @return 收件人用户 ID，去重升序
     */
    List<Long> listManagerIdsByWindow(Long windowId, Long restaurantId);

    /**
     * 覆盖式替换指定用户的全部数据范围。
     *
     * <p>写入后立即删除该用户的 Redis 范围缓存，使变更即时生效。</p>
     *
     * @param userId 用户 ID
     * @param scopes 新的范围列表；为空表示清空该用户的全部范围
     */
    void replaceScopes(Long userId, List<UserDataScopeDO> scopes);

    /**
     * 撤销指定用户的单条数据范围。
     *
     * <p>写入后立即删除该用户的 Redis 范围缓存，使变更即时生效。</p>
     *
     * @param userId  用户 ID
     * @param scopeId 范围记录 ID
     */
    void revokeScope(Long userId, Long scopeId);

    /**
     * 授予全平台范围。
     *
     * <p>仅用于引导期信任根：初始总经理必须带外获得全平台范围，
     * 之后的下沉授权由其发起。重复授予时保持幂等，不产生重复记录。</p>
     *
     * @param userId 用户 ID
     */
    void grantPlatformScope(Long userId);
}
