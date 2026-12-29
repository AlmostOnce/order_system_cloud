package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.statistics.mapper.AdminProductRankingMapper;
import com.hbue.ordering.statistics.model.ProductSalesAggregate;
import com.hbue.ordering.statistics.model.ProductWindowKey;
import com.hbue.ordering.statistics.service.AdminProductRankingService;
import com.hbue.ordering.statistics.service.StatisticsPreAggregationService;
import com.hbue.ordering.statistics.service.impl.AdminReportSupport.ResolvedScope;
import com.hbue.ordering.statistics.vo.AdminProductRankingVO;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端菜品销量排行业务实现。
 *
 * <p>范围解析、区间校验与名称补全统一复用 {@link AdminReportSupport}：实时聚合区间上限 366 天，
 * 区间被预聚合物化覆盖时放宽至 1096 天，超出返回 400；范围内没有档口时直接返回空列表，不执行聚合查询。
 * 排行先按份数取前 N 条，再只为这 N 个「档口 + 菜品」组合补最新菜名，避免为了展示名称扫描全区间明细。</p>
 *
 * <p>P3 起区间被预聚合覆盖时读取预聚合行、否则回退实时明细，结果按范围指纹与请求参数写入短时缓存。</p>
 *
 * @author order-system
 * @date 2026-12-29
 */
@Service
public class AdminProductRankingServiceImpl implements AdminProductRankingService {

    /**
     * 排行返回条数上限。
     */
    private static final int MAX_LIMIT = 100;

    /**
     * 菜品排行数据访问对象。
     */
    private final AdminProductRankingMapper rankingMapper;

    /**
     * 管理端报表共享支撑组件。
     */
    private final AdminReportSupport support;

    /**
     * 预聚合物化覆盖判断与读取服务。
     */
    private final StatisticsPreAggregationService aggregation;

    /**
     * 管理端报表短时缓存。
     */
    private final AdminReportCacheService cache;

    /**
     * 注入排行 Mapper、共享支撑组件、预聚合服务与报表缓存。
     *
     * @param rankingMapper 菜品排行数据访问对象
     * @param support       管理端报表共享支撑组件
     * @param aggregation   预聚合覆盖判断与读取服务
     * @param cache         管理端报表短时缓存
     */
    public AdminProductRankingServiceImpl(AdminProductRankingMapper rankingMapper,
                                          AdminReportSupport support,
                                          StatisticsPreAggregationService aggregation,
                                          AdminReportCacheService cache) {
        this.rankingMapper = rankingMapper;
        this.support = support;
        this.aggregation = aggregation;
        this.cache = cache;
    }

    /**
     * 查询区间内菜品销量排行。
     *
     * @param operatorId   当前登录操作者 ID
     * @param windowId     可选单个档口 ID；必须落在操作者范围内
     * @param restaurantId 可选食堂 ID；通过档口归属收窄范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @param limit        返回条数，1-100
     * @param sort         排序口径：quantity（默认）或 amount；其它值返回 400
     * @return 菜品销量排行
     */
    @Override
    public AdminProductRankingVO ranking(Long operatorId, Long windowId, Long restaurantId, LocalDateTime from,
                                         LocalDateTime to, int limit, String sort) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "排行条数只支持 1-100");
        }
        boolean sortByAmount = parseSortByAmount(sort);
        support.requireFixedRange(operatorId, from, to, AdminReportSupport.MAX_FIXED_RANGE_DAYS);
        ResolvedScope scope = support.resolveScope(operatorId, windowId, restaurantId);

        String cacheKey = cache.key("product-ranking", AdminReportSupport.scopeFingerprint(scope),
                from, to, limit, sortByAmount);
        AdminProductRankingVO cached = cache.get(cacheKey, AdminProductRankingVO.class);
        if (cached != null) {
            return cached;
        }
        AdminProductRankingVO result = compute(scope, from, to, limit, sortByAmount);
        cache.put(cacheKey, result);
        return result;
    }

    /**
     * 计算菜品排行；区间被预聚合物化覆盖时读取预聚合行，否则回退实时明细聚合。
     *
     * @param scope        已解析的数据范围
     * @param from         区间起点（含）
     * @param to           区间终点（不含）
     * @param limit        返回条数上限
     * @param sortByAmount 是否按行金额合计排序
     * @return 菜品销量排行
     */
    private AdminProductRankingVO compute(ResolvedScope scope, LocalDateTime from, LocalDateTime to,
                                          int limit, boolean sortByAmount) {
        List<Long> queryWindowIds = scope.queryWindowIds();
        if (queryWindowIds != null && queryWindowIds.isEmpty()) {
            // 范围内没有档口时不执行聚合，空结果的完整性标记按「无缺失」返回。
            return new AdminProductRankingVO(from, to, scope.requestedWindowId(), List.of(), true);
        }
        boolean covered = covered(from, to);

        // 先判定行金额完整性：即使排行结果为空也要如实告知历史明细是否缺少金额。
        Long missingAmountItems = covered
                ? aggregation.missingLineAmount(from, to, queryWindowIds)
                : rankingMapper.countMissingLineAmount(from, to, queryWindowIds);
        boolean amountComplete = missingAmountItems == null || missingAmountItems == 0L;

        List<ProductSalesAggregate> rows = covered
                ? aggregation.productRanking(from, to, queryWindowIds, limit, sortByAmount)
                : rankingMapper.selectProductRanking(from, to, queryWindowIds, limit, sortByAmount);
        if (rows == null || rows.isEmpty()) {
            return new AdminProductRankingVO(from, to, scope.requestedWindowId(), List.of(), amountComplete);
        }

        // 只为排行命中的组合补最新菜名，查询范围远小于整个区间。
        List<ProductWindowKey> pairs = new ArrayList<>(rows.size());
        List<Long> windowIds = new ArrayList<>(rows.size());
        for (ProductSalesAggregate row : rows) {
            pairs.add(new ProductWindowKey(row.getWindowId(), row.getProductId()));
            windowIds.add(row.getWindowId());
        }
        Map<String, String> productNames = new HashMap<>();
        List<ProductSalesAggregate> nameRows = covered
                ? aggregation.latestProductNames(from, to, pairs)
                : rankingMapper.selectLatestProductNames(from, to, pairs);
        if (nameRows != null) {
            for (ProductSalesAggregate row : nameRows) {
                if (row.getProductName() != null && !row.getProductName().isBlank()) {
                    productNames.put(pairKey(row.getWindowId(), row.getProductId()), row.getProductName());
                }
            }
        }
        Map<Long, String> windowNames = support.loadWindowNames(windowIds);

        List<AdminProductRankingVO.Item> items = new ArrayList<>(rows.size());
        for (ProductSalesAggregate row : rows) {
            items.add(new AdminProductRankingVO.Item(row.getProductId(),
                    productNames.get(pairKey(row.getWindowId(), row.getProductId())),
                    row.getWindowId(), windowNames.get(row.getWindowId()),
                    row.getPaidQuantity() == null ? 0L : row.getPaidQuantity(),
                    row.getGrossAmount() == null ? BigDecimal.ZERO : row.getGrossAmount()));
        }
        return new AdminProductRankingVO(from, to, scope.requestedWindowId(), items, amountComplete);
    }

    /**
     * 判断区间能否走预聚合；覆盖判断异常时回退实时明细。
     *
     * @param from 区间起点
     * @param to   区间终点
     * @return true 表示可走预聚合
     */
    private boolean covered(LocalDateTime from, LocalDateTime to) {
        try {
            return aggregation.isCovered(from, to);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /**
     * 解析并校验排行排序口径。
     *
     * <p>只接受白名单取值，避免把客户端原文拼进 SQL 的 ORDER BY；缺省或空串按份数排序，
     * 未知值返回 400 让调用方尽早发现参数错误。</p>
     *
     * @param sort 客户端排序参数
     * @return true 表示按明细行金额合计排序；false 表示按份数排序
     */
    static boolean parseSortByAmount(String sort) {
        if (sort == null || sort.isBlank() || "quantity".equalsIgnoreCase(sort.trim())) {
            return false;
        }
        if ("amount".equalsIgnoreCase(sort.trim())) {
            return true;
        }
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, "排行排序只支持 quantity、amount");
    }

    /**
     * 构造档口与菜品组合的映射键。
     *
     * @param windowId  档口 ID
     * @param productId 菜品 ID
     * @return 映射键
     */
    private static String pairKey(Long windowId, Long productId) {
        return windowId + ":" + productId;
    }
}
