package com.hbue.ordering.comment.service.impl;

import tools.jackson.databind.ObjectMapper;
import com.hbue.ordering.comment.client.CommentScopeClient;
import com.hbue.ordering.comment.client.CommentWindowClient;
import com.hbue.ordering.comment.client.vo.CommentUserScopeVO;
import com.hbue.ordering.comment.client.vo.CommentWindowInfoVO;
import com.hbue.ordering.comment.service.ReviewAuthorityService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.role.RoleCode;
import com.hbue.ordering.common.core.scope.UserScopeSnapshot;
import com.hbue.ordering.common.redis.AuthzCacheKeys;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.response.ApiResponse;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 评价修改与删除的鉴权实现。
 *
 * <p>判定顺序固定为：作者本人 → 总经理/餐厅经理的数据范围。
 * 先判作者是为了让本人在自身角色缺失时仍能管理自己的评价；随后只对经理角色做范围判定。
 * 按 2026-12-30 确认的口径，店主与系统管理员不参与评价改删，传入这些角色会落到
 * "只能操作自己发布的评价"的拒绝路径；店主仍保留评价回复与讨论隐藏能力，
 * 那两条路径不经过本鉴权类（回复不校验档口范围，隐藏由讨论服务逐档口校验）。</p>
 *
 * <p>总经理的数据范围为平台级（{@code platform=true}），覆盖全部档口；餐厅经理的范围是
 * 餐厅编号，评价只保存档口编号，因此只有餐厅经理需要再向商品服务查询档口归属。
 * 只有确实存在餐厅范围时才发起这次查询，避免给直接授权档口或平台范围的管理员增加无谓调用。</p>
 *
 * <p>数据范围以用户服务为唯一事实来源，结果缓存到 Redis（键 {@code authz:user-scope:{userId}}，
 * 与订单、商品服务共用同一份缓存，撤销范围时由用户服务主动删除）。缓存读取失败回源查询，
 * 缓存写入失败不影响本次判定。</p>
 *
 * <p>失败语义：无权限返回 403（评价是公开资源，不需要用 404 隐藏存在性）；
 * 范围或档口归属无法确认时返回 503，绝不因为依赖不可用而降级放行。</p>
 *
 * @author order-system
 * @date 2026-11-25
 */
@Service
public class ReviewAuthorityServiceImpl implements ReviewAuthorityService {

    /**
     * 当前类日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(ReviewAuthorityServiceImpl.class);

    /**
     * 用户数据范围内部客户端。
     */
    private final CommentScopeClient scopeClient;

    /**
     * 档口内部查询客户端。
     */
    private final CommentWindowClient windowClient;

    /**
     * Redis 基础操作服务，用于缓存范围快照。
     */
    private final RedisOperationsService redis;

    /**
     * JSON 编解码器，用于序列化范围缓存。
     */
    private final ObjectMapper json;

    /**
     * 服务间共享内部令牌。
     */
    private final String internalToken;

    /**
     * 创建评价鉴权服务。
     *
     * @param scopeClient   用户数据范围内部客户端
     * @param windowClient  档口内部查询客户端
     * @param redis         Redis 基础操作服务
     * @param json          JSON 编解码器
     * @param internalToken 服务间共享内部令牌
     */
    public ReviewAuthorityServiceImpl(CommentScopeClient scopeClient, CommentWindowClient windowClient,
                                      RedisOperationsService redis, ObjectMapper json,
                                      @Value("${internal.scope.token:}") String internalToken) {
        this.scopeClient = scopeClient;
        this.windowClient = windowClient;
        this.redis = redis;
        this.json = json;
        this.internalToken = internalToken;
    }

    /**
     * 校验操作者是否可以修改或删除指定评价。
     *
     * @param operatorId 当前登录用户编号
     * @param roles      当前登录用户的角色编码集合
     * @param ownerId    评价作者编号
     * @param windowId   评价所属档口编号
     */
    @Override
    public void requireManageable(Long operatorId, List<String> roles, Long ownerId, Long windowId) {
        if (operatorId == null || operatorId <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "请先登录");
        }
        // 作者本人始终可管理自己的评价，不受角色与数据范围影响。
        if (operatorId.equals(ownerId)) {
            return;
        }
        // 只有总经理与餐厅经理属于评价改删管理角色；店主、系统管理员与其他角色到这里即越权。
        // 总经理的平台范围与餐厅经理的餐厅范围统一交给 coversWindow 判定，避免角色分支绕过范围事实。
        if (!hasAnyManagerRole(roles)) {
            throw forbidden("只能操作自己发布的评价");
        }
        if (!coversWindow(operatorId, windowId)) {
            throw forbidden("没有管理该档口评价的权限");
        }
    }

    /**
     * 校验角色是否属于评价管理角色（餐厅经理或总经理）。
     *
     * <p>服务层与控制器注解双重把关：即使绕过控制器直接调用服务，店主、系统管理员
     * 与普通学生也无法通过评价管理列表或改删入口。</p>
     *
     * @param roles 当前登录用户的角色编码集合，可空
     */
    @Override
    public void requireManagerRole(List<String> roles) {
        if (!hasAnyManagerRole(roles)) {
            throw forbidden("没有管理评价的权限");
        }
    }

    /**
     * 解析操作者可见的档口范围。
     *
     * <p>平台范围直接返回不限档口；餐厅范围必须经商品服务展开为下属档口，与直接档口
     * 授权合并。范围读取失败或展开失败时抛出 503，绝不降级放行。</p>
     *
     * @param operatorId 当前登录用户编号
     * @return 可见档口范围
     */
    @Override
    public VisibleWindowScope resolveVisibleWindows(Long operatorId) {
        if (operatorId == null || operatorId <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "请先登录");
        }
        UserScopeSnapshot scopes = loadScopes(operatorId);
        if (scopes.isPlatformScope()) {
            return new VisibleWindowScope(true, Collections.emptySet());
        }
        Set<Long> windows = new LinkedHashSet<>();
        for (Long windowId : scopes.getWindowIds()) {
            if (windowId != null && windowId > 0) {
                windows.add(windowId);
            }
        }
        if (!scopes.getRestaurantIds().isEmpty()) {
            windows.addAll(expandRestaurantWindows(scopes.getRestaurantIds()));
        }
        return new VisibleWindowScope(false, windows);
    }

    /**
     * 判断操作者的数据范围是否覆盖指定档口。
     *
     * @param operatorId 当前登录用户编号
     * @param windowId   目标档口编号
     * @return 覆盖时返回 true
     */
    @Override
    public boolean coversWindow(Long operatorId, Long windowId) {
        if (windowId == null || windowId <= 0) {
            return false;
        }
        UserScopeSnapshot scopes = loadScopes(operatorId);
        // 全平台范围或直接授权的档口范围命中时，无需再查档口归属。
        if (scopes.coversWindow(windowId)) {
            return true;
        }
        if (scopes.getRestaurantIds().isEmpty()) {
            return false;
        }
        Long restaurantId = windowRestaurant(windowId);
        return restaurantId != null && scopes.coversRestaurant(restaurantId);
    }

    /**
     * 查询数据范围快照，优先读缓存。
     *
     * @param userId 用户编号
     * @return 范围快照；用户无任何范围时返回空快照
     */
    private UserScopeSnapshot loadScopes(Long userId) {
        if (userId == null) {
            return UserScopeSnapshot.empty(null);
        }
        String cacheKey = AuthzCacheKeys.userScope(userId);
        CommentUserScopeVO cached = readCache(cacheKey);
        if (cached != null) {
            return toSnapshot(cached, userId);
        }
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "内部调用凭据未配置");
        }
        ApiResponse<CommentUserScopeVO> response;
        try {
            response = scopeClient.getScopes(userId, internalToken);
        } catch (FeignException exception) {
            log.warn("查询用户数据范围失败，userId={}, httpStatus={}", userId, exception.status());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认数据范围，请稍后重试");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            // 范围查询失败不能当成"没有范围"继续处理，否则依赖恢复前后行为不一致。
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认数据范围，请稍后重试");
        }
        writeCache(cacheKey, response.getData());
        return toSnapshot(response.getData(), userId);
    }

    /**
     * 把餐厅范围展开为下属档口编号集合。
     *
     * <p>餐厅经理的数据范围只保存餐厅编号，评价表按档口编号存储；展开依赖商品服务
     * {@code /internal/windows/ids}。远程失败、响应异常或未配置内部凭据时均按 503
     * fail-closed 处理，不能当作空集合返回，否则用户会看到“范围内没有评价”的假象，
     * 更严重的是可能把错误态误判为全平台。</p>
     *
     * @param restaurantIds 餐厅编号集合，调用方保证非空
     * @return 下属档口编号列表；餐厅暂无档口时返回空列表
     */
    private Set<Long> expandRestaurantWindows(Set<Long> restaurantIds) {
        // 先过滤非法编号，避免 List.copyOf 遇到 null 直接抛空指针并掩盖真实范围事实。
        List<Long> validIds = restaurantIds == null ? List.of() : restaurantIds.stream()
                .filter(id -> id != null && id > 0)
                .distinct()
                .toList();
        if (validIds.isEmpty()) {
            return Collections.emptySet();
        }
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "内部调用凭据未配置");
        }
        ApiResponse<List<Long>> response;
        try {
            response = windowClient.getWindowIdsByRestaurants(validIds, internalToken);
        } catch (RuntimeException exception) {
            log.warn("展开餐厅档口范围失败，restaurantIds={}", restaurantIds);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认餐厅档口范围，请稍后重试");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认餐厅档口范围，请稍后重试");
        }
        // 只保留正整数档口编号，防止异常响应写入 IN 条件。
        Set<Long> windows = new LinkedHashSet<>();
        if (response.getData() != null) {
            for (Long windowId : response.getData()) {
                if (windowId != null && windowId > 0) {
                    windows.add(windowId);
                }
            }
        }
        return windows;
    }

    /**
     * 查询档口所属餐厅。
     *
     * @param windowId 档口编号
     * @return 餐厅编号；档口不存在时返回 null
     */
    private Long windowRestaurant(Long windowId) {
        if (internalToken == null || internalToken.isBlank()) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "内部调用凭据未配置");
        }
        ApiResponse<CommentWindowInfoVO> response;
        try {
            response = windowClient.getWindow(windowId, internalToken);
        } catch (FeignException exception) {
            log.warn("查询档口归属失败，windowId={}, httpStatus={}", windowId, exception.status());
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认档口归属，请稍后重试");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认档口归属，请稍后重试");
        }
        return response.getData() == null ? null : response.getData().restaurantId();
    }

    /**
     * 从 Redis 读取范围缓存。
     *
     * @param cacheKey 缓存键
     * @return 缓存的范围；未命中或缓存损坏时返回 null
     */
    private CommentUserScopeVO readCache(String cacheKey) {
        try {
            String cached = redis.getValue(cacheKey);
            if (cached == null || cached.isBlank()) {
                return null;
            }
            return json.readValue(cached, CommentUserScopeVO.class);
        } catch (RuntimeException exception) {
            // 缓存故障不应阻断鉴权，回退到实时查询。
            log.warn("读取用户数据范围缓存失败，回退实时查询：key={}", cacheKey);
            return null;
        }
    }

    /**
     * 把范围写入 Redis 缓存。
     *
     * @param cacheKey 缓存键
     * @param scope    范围事实
     */
    private void writeCache(String cacheKey, CommentUserScopeVO scope) {
        try {
            redis.setValue(cacheKey, json.writeValueAsString(scope), AuthzCacheKeys.USER_SCOPE_TTL);
        } catch (RuntimeException exception) {
            // 写入失败只影响下次是否回源，不影响本次判定结果。
            log.warn("写入用户数据范围缓存失败：key={}", cacheKey);
        }
    }

    /**
     * 把内部契约对象转换为范围快照。
     *
     * @param scope  内部契约范围对象
     * @param userId 用户编号
     * @return 范围快照
     */
    private UserScopeSnapshot toSnapshot(CommentUserScopeVO scope, Long userId) {
        return new UserScopeSnapshot(userId, scope.platform(),
                toIdSet(scope.windowIds()), toIdSet(scope.restaurantIds()));
    }

    /**
     * 把编号列表转换为集合。
     *
     * @param ids 编号列表，可空
     * @return 只读编号集合
     */
    private Set<Long> toIdSet(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptySet();
        }
        return new LinkedHashSet<>(ids);
    }

    /**
     * 判断是否持有指定角色。
     *
     * @param roles 角色编码集合，可空
     * @param role  目标角色
     * @return 持有时返回 true
     */
    private boolean hasRole(List<String> roles, RoleCode role) {
        return roles != null && roles.contains(role.getCode());
    }

    /**
     * 判断是否持有可管理他人评价的经理角色。
     *
     * <p>按 2026-12-30 口径只包含餐厅经理与总经理：总经理由平台范围覆盖全部档口，
     * 餐厅经理按餐厅范围覆盖下属档口。普通学生、店主与系统管理员命中该分支说明在操作他人评价，
     * 都按越权拒绝；店主仍可通过讨论隐藏接口处理违规讨论，但不能再改删评价。</p>
     *
     * @param roles 角色编码集合，可空
     * @return 持有任一经理角色时返回 true
     */
    private boolean hasAnyManagerRole(List<String> roles) {
        return hasRole(roles, RoleCode.RESTAURANT_MANAGER)
                || hasRole(roles, RoleCode.GENERAL_MANAGER);
    }

    /**
     * 构造统一的越权异常。
     *
     * @param message 提示信息
     * @return 越权异常
     */
    private BusinessException forbidden(String message) {
        return new BusinessException(CommonErrorCode.FORBIDDEN, message);
    }
}
