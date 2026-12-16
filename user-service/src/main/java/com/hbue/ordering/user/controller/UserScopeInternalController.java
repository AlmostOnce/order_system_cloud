package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.core.scope.DataScopeType;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import com.hbue.ordering.user.api.vo.UserScopeVO;
import com.hbue.ordering.user.model.UserDataScopeDO;
import com.hbue.ordering.user.service.UserDataScopeService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户数据范围内部查询接口。
 *
 * <p>供其他业务服务查询某用户的数据范围，使用共享密钥鉴权，
 * 不暴露给外部客户端。范围事实只由 user-service 提供，
 * 各服务不得自行推导或采信客户端传入的范围参数。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@RestController
@Tag(name = "内部接口（服务间调用）")
@RequestMapping("/internal/users")
public class UserScopeInternalController {

    /**
     * 数据范围业务服务。
     */
    private final UserDataScopeService userDataScopeService;

    /**
     * 内部调用令牌校验器。
     */
    private final InternalScopeTokenVerifier internalScopeTokenVerifier;

    /**
     * 创建数据范围内部查询接口。
     *
     * @param userDataScopeService       数据范围业务服务
     * @param internalScopeTokenVerifier 内部调用令牌校验器
     */
    public UserScopeInternalController(
            UserDataScopeService userDataScopeService,
            InternalScopeTokenVerifier internalScopeTokenVerifier
    ) {
        this.userDataScopeService = userDataScopeService;
        this.internalScopeTokenVerifier = internalScopeTokenVerifier;
    }

    /**
     * 反查能管理指定档口的店主与餐厅经理。
     *
     * <p>订单服务据此确定商家待办通知的收件人；角色与范围由本服务给出，
     * 调用方不得自行推导。共享密钥校验失败统一 401。</p>
     *
     * @param windowId      档口 ID
     * @param restaurantId  档口所属餐厅 ID
     * @param internalToken 服务间共享密钥
     * @return 收件人用户 ID 列表
     */
    @GetMapping("/managers-by-window")
    public ApiResponse<List<Long>> managersByWindow(
            @RequestParam("windowId") Long windowId,
            @RequestParam("restaurantId") Long restaurantId,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken
    ) {
        internalScopeTokenVerifier.verify(internalToken);
        return ApiResponse.success(userDataScopeService.listManagerIdsByWindow(windowId, restaurantId));
    }

    /**
     * 查询指定用户的数据范围。
     *
     * @param userId        用户 ID
     * @param internalToken 服务间共享密钥
     * @return 用户数据范围
     * @throws com.hbue.ordering.common.core.exception.BusinessException 共享密钥无效时拒绝内部查询
     */
    @GetMapping("/{userId}/scopes")
    public ApiResponse<UserScopeVO> getScopes(
            @PathVariable("userId") Long userId,
            @RequestHeader(value = "X-Internal-Token", required = false)
            String internalToken
    ) {
        // 内部调用必须携带正确的共享密钥，失败时统一返回 401。
        internalScopeTokenVerifier.verify(internalToken);

        // 汇总用户持有的全部范围。
        List<Long> windowIds = new ArrayList<>();
        List<Long> restaurantIds = new ArrayList<>();
        boolean platform = false;
        for (UserDataScopeDO scope : userDataScopeService.listByUserId(userId)) {
            DataScopeType scopeType = DataScopeType.findByCode(scope.getScopeType());
            if (scopeType == null) {
                // 不将数据库中无法识别的范围编码解释成任何授权能力。
                continue;
            }
            switch (scopeType) {
                case WINDOW -> windowIds.add(scope.getScopeRef());
                case RESTAURANT -> restaurantIds.add(scope.getScopeRef());
                case PLATFORM -> platform = true;
            }
        }

        // 对外只返回已识别的范围类型，平台范围以独立标志表示。
        UserScopeVO userScopeVO = UserScopeVO.builder()
                .userId(userId)
                .platform(platform)
                .windowIds(windowIds)
                .restaurantIds(restaurantIds)
                .build();
        return ApiResponse.success(userScopeVO);
    }
}
