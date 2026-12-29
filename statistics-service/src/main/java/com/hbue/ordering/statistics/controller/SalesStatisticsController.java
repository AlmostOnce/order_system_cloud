package com.hbue.ordering.statistics.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.statistics.service.SalesStatisticsService;
import com.hbue.ordering.statistics.vo.SalesRankingVO;
import com.hbue.ordering.statistics.vo.WindowMonthlySalesVO;
import com.hbue.ordering.statistics.vo.WindowProductMonthlySalesVO;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 学生端销量查询接口。
 *
 * <p>所有入口只允许 CUSTOMER；接口返回商品和窗口的聚合销量，不暴露订单、用户或支付明细。</p>
 */
@RestController
@RequestMapping("/statistics")
public class SalesStatisticsController {
    private final SalesStatisticsService statistics;

    /**
     * Controller 只负责 HTTP 参数和响应封装，统计口径与缓存行为归 Service。
     */
    public SalesStatisticsController(SalesStatisticsService statistics) {
        this.statistics = statistics;
    }

    /**
     * 查询菜品销量榜；period 缺省为 ALL 累计总榜，MONTH 为当前自然月月榜，WEEK 为当前 ISO 自然周周榜。
     *
     * <p>服务端将榜单长度限制为 1 至 100，周期只接受 ALL/MONTH/WEEK，其他取值返回 400。
     * 三种榜单响应结构一致，前端只需切换请求周期并复用同一列表渲染。</p>
     */
    @GetMapping("/rankings/sales")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<SalesRankingVO> ranking(@RequestParam(name = "limit", defaultValue = "50") int limit,
                                               @RequestParam(name = "period", defaultValue = "ALL") String period) {
        return ApiResponse.success(statistics.listRanking(limit, period));
    }

    /**
     * 首页使用一个有界目录请求读取当前自然月所有窗口销量，避免 N+1 请求。
     */
    @GetMapping("/windows/monthly-sales")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<WindowMonthlySalesVO> monthlyWindows() {
        return ApiResponse.success(statistics.listWindowMonthlySales());
    }

    /**
     * 点餐页一次读取单窗口总销量和其菜品月销量，窗口范围按正数主键校验。
     */
    @GetMapping("/windows/{windowId}/monthly-sales")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<WindowProductMonthlySalesVO> monthlyWindowProducts(
            @PathVariable("windowId") Long windowId) {
        return ApiResponse.success(statistics.getWindowMonthlySales(windowId));
    }
}
