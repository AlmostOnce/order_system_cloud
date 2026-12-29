package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.vo.AdminOverviewVO;
import com.hbue.ordering.statistics.vo.AdminSalesReportVO;

import java.time.LocalDateTime;

/**
 * 管理端经营报表业务接口。
 *
 * <p>销售流水与营业额的统计职责统一由统计服务承担：订单服务只发布已支付事实，
 * 报表读取统计服务本地事实表并按操作者数据范围聚合。</p>
 *
 * @author order-system
 * @date 2026-11-30
 */
public interface AdminSalesReportService {

    /**
     * 汇总指定时间区间与数据范围的经营数据。
     *
     * <p>{@code compare} 让服务端在同一个响应里附带环比 / 同比基期：取 {@code PREVIOUS}
     * 时返回等长的上一个周期，取 {@code YEAR} 时返回去年同期，取 {@code BOTH} 时两者都返回。
     * 基期与主报表同口径、同档口范围，前端据此直接计算涨跌，不需要二次请求。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；为空表示不按单个档口过滤
     * @param restaurantId 可选食堂 ID；服务端通过档口归属把范围收窄到该食堂
     * @param bucket       趋势粒度：HOUR、DAY、WEEK、MONTH、YEAR，空值默认 DAY
     * @param compare      对比口径：PREVIOUS、YEAR、BOTH，空值或 NONE 表示不返回对比
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 汇总值、分档口明细、趋势点，以及请求的对比基期
     */
    AdminSalesReportVO summarize(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                                 LocalDateTime from, LocalDateTime to);

    /**
     * 输出运营工作台首页使用的轻量概览。
     *
     * <p>与完整报表共用同一套范围与聚合口径，但只返回标量、趋势、销售额最高的若干档口
     * 与环比标量；对比基期只返回标量，不返回基期明细与趋势。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；为空表示不按单个档口过滤
     * @param restaurantId 可选食堂 ID；服务端通过档口归属把范围收窄到该食堂
     * @param bucket       趋势粒度：HOUR、DAY、WEEK、MONTH、YEAR，空值默认 DAY
     * @param compare      仅支持 PREVIOUS；空值或 NONE 表示不返回环比
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @param topLimit     返回销售额最高的档口数，默认 8，范围 1-20
     * @return 轻量概览
     */
    AdminOverviewVO overview(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                             LocalDateTime from, LocalDateTime to, int topLimit);

    /**
     * 生成经营报表 CSV。
     *
     * <p>导出内容与页面报表使用同一份聚合结果，含 UTF-8 BOM、字段转义与公式注入防护。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID
     * @param restaurantId 可选食堂 ID
     * @param bucket       趋势粒度
     * @param compare      对比口径
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @return 带 BOM 的 CSV 字节
     */
    byte[] exportCsv(Long operatorId, Long windowId, Long restaurantId, String bucket, String compare,
                     LocalDateTime from, LocalDateTime to);
}
