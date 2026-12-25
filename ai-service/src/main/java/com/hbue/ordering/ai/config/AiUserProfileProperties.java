package com.hbue.ordering.ai.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 用户画像摘要（L2）配置，前缀 {@code ai.profile}。
 *
 * <p>画像由用户真实订单派生并落库缓存，不采信模型自述。所有阈值都有硬边界校验，
 * 防止误配把过多历史订单拉进对话请求路径，或让过期画像无限期留在库里。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
@ConfigurationProperties(prefix = "ai.profile")
public class AiUserProfileProperties {

    /** 总开关：关闭时完全不读画像表、不查订单，也不向 Prompt 注入画像。 */
    private boolean enabled = true;

    /** 入模画像摘要最大 UTF-16 码元长度，上限 200，默认 120。 */
    private int maxSummaryChars = 120;

    /** 画像有效期天数：重算后 expires_at = now + ttlDays，过期即不再入模，默认 7 天。 */
    private int ttlDays = 7;

    /** 参与派生的订单回溯天数，只统计近 N 天订单，默认 90 天。 */
    private int lookbackDays = 90;

    /** 生成画像所需的最少有效订单笔数；不足视为冷启动，不写画像也不入模，默认 3 笔。 */
    private int minOrders = 3;

    /** 单次向订单服务拉取本人订单的分页大小，上限 50（与 /orders/list 上限一致），默认 50。 */
    private int orderPageSize = 50;

    /** 最多翻页次数，限制单次派生对 order-service 的调用量，默认 2 页（最多 100 笔订单）。 */
    private int orderMaxPages = 2;

    /**
     * 单次画像派生最多回查多少笔订单详情，默认 20，上限 50。
     *
     * <p>订单列表接口不返回菜品明细，实选规格口味只能逐单查详情；该上限把详情调用量
     * 限制在可控范围，避免历史订单很多的用户一次重算触发过多下游请求。</p>
     */
    private int detailMaxOrders = 20;

    /** 空画像/冷启动结果在内存中的负缓存分钟数，避免无订单用户在每轮对话都重复请求订单服务。 */
    private int emptyCacheMinutes = 30;

    /** 入模时展示的常点窗口最大名称个数，默认 3 个。 */
    private int summaryTopWindows = 3;

    /** 入模时展示的口味标签最大个数，默认 4 个。 */
    private int summaryTopTastes = 4;

    /** 过期画像定时清理 cron，默认每日 03:40 执行。 */
    private String cleanupCron = "0 40 3 * * *";

    /**
     * 启动时校验配置边界，非法配置直接拒绝启动而不是带病运行。
     */
    @PostConstruct
    public void validate() {
        if (maxSummaryChars < 40 || maxSummaryChars > 200) {
            throw new IllegalStateException("ai.profile.max-summary-chars 必须在 40~200 之间");
        }
        if (ttlDays < 1 || ttlDays > 30) {
            throw new IllegalStateException("ai.profile.ttl-days 必须在 1~30 之间");
        }
        if (lookbackDays < 7 || lookbackDays > 365) {
            throw new IllegalStateException("ai.profile.lookback-days 必须在 7~365 之间");
        }
        if (minOrders < 1 || minOrders > 50) {
            throw new IllegalStateException("ai.profile.min-orders 必须在 1~50 之间");
        }
        if (orderPageSize < 1 || orderPageSize > 50) {
            throw new IllegalStateException("ai.profile.order-page-size 必须在 1~50 之间");
        }
        if (orderMaxPages < 1 || orderMaxPages > 5) {
            throw new IllegalStateException("ai.profile.order-max-pages 必须在 1~5 之间");
        }
        if (detailMaxOrders < 1 || detailMaxOrders > 50) {
            throw new IllegalStateException("ai.profile.detail-max-orders 必须在 1~50 之间");
        }
        if (emptyCacheMinutes < 1 || emptyCacheMinutes > 240) {
            throw new IllegalStateException("ai.profile.empty-cache-minutes 必须在 1~240 之间");
        }
        if (summaryTopWindows < 1 || summaryTopWindows > 5 || summaryTopTastes < 1 || summaryTopTastes > 6) {
            throw new IllegalStateException("ai.profile 摘要标签数量超出允许范围");
        }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public int getMaxSummaryChars() { return maxSummaryChars; }
    public void setMaxSummaryChars(int maxSummaryChars) { this.maxSummaryChars = maxSummaryChars; }
    public int getTtlDays() { return ttlDays; }
    public void setTtlDays(int ttlDays) { this.ttlDays = ttlDays; }
    public int getLookbackDays() { return lookbackDays; }
    public void setLookbackDays(int lookbackDays) { this.lookbackDays = lookbackDays; }
    public int getMinOrders() { return minOrders; }
    public void setMinOrders(int minOrders) { this.minOrders = minOrders; }
    public int getOrderPageSize() { return orderPageSize; }
    public void setOrderPageSize(int orderPageSize) { this.orderPageSize = orderPageSize; }
    public int getOrderMaxPages() { return orderMaxPages; }
    public void setOrderMaxPages(int orderMaxPages) { this.orderMaxPages = orderMaxPages; }
    public int getDetailMaxOrders() { return detailMaxOrders; }
    public void setDetailMaxOrders(int detailMaxOrders) { this.detailMaxOrders = detailMaxOrders; }
    public int getEmptyCacheMinutes() { return emptyCacheMinutes; }
    public void setEmptyCacheMinutes(int emptyCacheMinutes) { this.emptyCacheMinutes = emptyCacheMinutes; }
    public int getSummaryTopWindows() { return summaryTopWindows; }
    public void setSummaryTopWindows(int summaryTopWindows) { this.summaryTopWindows = summaryTopWindows; }
    public int getSummaryTopTastes() { return summaryTopTastes; }
    public void setSummaryTopTastes(int summaryTopTastes) { this.summaryTopTastes = summaryTopTastes; }
    public String getCleanupCron() { return cleanupCron; }
    public void setCleanupCron(String cleanupCron) { this.cleanupCron = cleanupCron; }
}
