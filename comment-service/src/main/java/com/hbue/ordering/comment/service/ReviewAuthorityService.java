package com.hbue.ordering.comment.service;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 评价修改与删除的操作者鉴权。
 *
 * <p>角色门禁（{@code @PreAuthorize}）只回答"这一类接口你能不能进"，本服务回答
 * "这一条评价你能不能改"。两者必须同时通过，且判定只使用服务端事实：
 * 评价归属、评价所属档口、用户在用户服务中的实时数据范围，不采信任何客户端参数。</p>
 *
 * <p>规则（2026-12-30 确认口径）：</p>
 * <ul>
 *   <li>评价作者本人始终可以修改、删除自己的评价；</li>
 *   <li>总经理按平台范围覆盖全部档口，餐厅经理按餐厅范围覆盖本餐厅下属档口；</li>
 *   <li>店主不再参与评价改删（仅保留讨论回复与隐藏），系统管理员不参与评价管理；</li>
 *   <li>其余情况（普通学生操作他人评价、店主操作他人评价、经理越范围操作）一律拒绝。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-11-25
 */
public interface ReviewAuthorityService {

    /**
     * 校验操作者是否可以修改或删除指定评价。
     *
     * @param operatorId 当前登录用户编号
     * @param roles      当前登录用户的角色编码集合，来自服务端解析后的 JWT 声明
     * @param ownerId    评价作者编号
     * @param windowId   评价所属档口编号
     * @throws com.hbue.ordering.common.core.exception.BusinessException
     *         无权限时抛出 403；无法确认数据范围时抛出 503
     */
    void requireManageable(Long operatorId, List<String> roles, Long ownerId, Long windowId);

    /**
     * 判断操作者的数据范围是否覆盖指定档口。
     *
     * <p>供需要"先判断再决定返回码"的场景使用，判定口径与
     * {@link #requireManageable(Long, List, Long, Long)} 中的范围部分保持一致：
     * 平台范围覆盖全部档口，直授权限按档口编号匹配，餐厅范围经商品服务换算档口归属。
     * 范围查询失败时抛 503，不能降级为 false 或 true。</p>
     *
     * @param operatorId 当前登录用户编号
     * @param windowId   目标档口编号
     * @return 覆盖时返回 true
     */
    boolean coversWindow(Long operatorId, Long windowId);

    /**
     * 校验角色是否属于评价管理角色（餐厅经理或总经理）。
     *
     * <p>供管理端列表等只做范围读取、不走单条改删鉴权的接口复用，角色判断口径与
     * {@link #requireManageable(Long, List, Long, Long)} 完全一致；店主、系统管理员、
     * 普通学生都会抛出 403，避免只在控制器注解上收口导致服务层口径漂移。</p>
     *
     * @param roles 当前登录用户的角色编码集合，可空
     * @throws com.hbue.ordering.common.core.exception.BusinessException 不持有经理角色时抛出 403
     */
    void requireManagerRole(List<String> roles);

    /**
     * 解析操作者可见的档口范围，供管理端按范围过滤评价列表。
     *
     * <p>平台范围返回 {@code platform=true}（不限档口）；非平台范围把直接档口授权与
     * 餐厅范围展开后的下属档口合并为可见集合。餐厅范围展开依赖商品服务内部接口，
     * 调用失败时抛 503 fail-closed，绝不把失败当成“无范围”或“全平台”。</p>
     *
     * @param operatorId 当前登录用户编号
     * @return 可见档口范围；范围内没有任何档口时 {@code windowIds} 为空集合
     * @throws com.hbue.ordering.common.core.exception.BusinessException 身份无效抛 401；范围或档口无法确认抛 503
     */
    VisibleWindowScope resolveVisibleWindows(Long operatorId);

    /**
     * 操作者可见的档口范围快照。
     *
     * <p>集合在构造时复制并包装为只读，避免调用链后续修改影响本次判定；{@code platform=true}
     * 表示全平台不限档口，此时 {@code windowIds} 固定为空集合，调用方应先看 {@code platform}。</p>
     *
     * @param platform  是否全平台范围
     * @param windowIds 可见档口编号集合，非空列表模式下至少包含直接授权与餐厅展开后的档口
     */
    record VisibleWindowScope(boolean platform, Set<Long> windowIds) {
        public VisibleWindowScope {
            windowIds = windowIds == null
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(windowIds));
        }
    }
}
