package com.hbue.ordering.comment.client;

import com.hbue.ordering.comment.client.vo.CommentWindowInfoVO;
import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

/**
 * 商品服务内部查询客户端（档口、餐厅范围与展示名称）。
 *
 * <p>餐厅经理的数据范围是餐厅编号集合，而评价只保存档口编号。判断餐厅经理能否管理某条评价时，
 * 需要先把档口换算为所属餐厅，这一步由商品服务提供权威映射。管理端按范围列出菜品评价时，
 * 还需要把餐厅范围展开为档口集合并补全档口、菜品名称，同样由商品服务内部接口提供。</p>
 *
 * <p>该路径不在网关白名单内，只能携带服务间共享内部令牌调用。范围类查询失败必须按
 * 503 fail-closed 处理；纯展示名称查询失败可降级为空名称，不阻断评价正文返回。</p>
 *
 * @author order-system
 * @date 2026-11-25
 */
@FeignClient(name = "product-service", contextId = "commentWindowClient")
public interface CommentWindowClient {

    /**
     * 查询档口所属餐厅。
     *
     * @param windowId      档口编号
     * @param internalToken 服务间共享内部令牌
     * @return 档口信息；档口不存在时 {@code data} 为 null
     */
    @GetMapping("/internal/windows/{windowId}")
    ApiResponse<CommentWindowInfoVO> getWindow(
            @PathVariable("windowId") Long windowId,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    /**
     * 按餐厅批量查询下属档口编号。
     *
     * <p>用于把餐厅经理持有的大范围餐厅授权展开为可查询的档口集。调用方保证餐厅集合非空；
     * 远程不可用时返回失败响应或抛出异常，评论服务会按 503 拒绝本次列表查询，不能把失败
     * 解释为空范围或全平台范围。</p>
     *
     * @param restaurantIds 餐厅编号集合
     * @param internalToken 服务间共享内部令牌
     * @return 餐厅下属档口编号列表；餐厅暂无档口时为空列表
     */
    @GetMapping("/internal/windows/ids")
    ApiResponse<List<Long>> getWindowIdsByRestaurants(
            @RequestParam("restaurantIds") List<Long> restaurantIds,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    /**
     * 批量读取档口名称。
     *
     * <p>名称仅用于管理端展示补全，单批最多 100 个编号；缺失或停用档口可能不在返回映射中，
     * 由调用方回退展示编号，不把名称缺失当成业务失败。</p>
     *
     * @param windowIds     档口编号集合
     * @param internalToken 服务间共享内部令牌
     * @return 档口编号到名称的映射
     */
    @GetMapping("/internal/windows/names")
    ApiResponse<Map<Long, String>> getWindowNames(
            @RequestParam("windowIds") List<Long> windowIds,
            @RequestHeader("X-Internal-Token") String internalToken
    );

    /**
     * 批量读取菜品名称。
     *
     * <p>评价只保存菜品编号，管理端列表需要补全名称；单批最多 100 个编号。已下架菜品
     * 仍会返回名称，缺失菜品由前端回退展示编号。</p>
     *
     * @param productIds    菜品编号集合
     * @param internalToken 服务间共享内部令牌
     * @return 菜品编号到名称的映射
     */
    @GetMapping("/internal/products/names")
    ApiResponse<Map<Long, String>> getProductNames(
            @RequestParam("productIds") List<Long> productIds,
            @RequestHeader("X-Internal-Token") String internalToken
    );
}
