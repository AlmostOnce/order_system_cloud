package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.api.client.OrderSalesInternalClient;
import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;
import com.hbue.ordering.statistics.messaging.SalesPaidEvent;
import com.hbue.ordering.statistics.service.SalesProjectionService;
import com.hbue.ordering.statistics.service.SalesRankingCacheService;
import com.hbue.ordering.statistics.service.SalesStatisticsService;
import com.hbue.ordering.statistics.vo.SalesRankingVO;
import com.hbue.ordering.statistics.vo.WindowMonthlySalesVO;
import com.hbue.ordering.statistics.vo.WindowProductMonthlySalesVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * 统计业务编排实现。
 *
 * <p>HTTP 查询只读本地投影；RocketMQ 的 V3 事件使用消息携带的金额与菜品快照，V1/V2 历史事件才通过
 * 受内部令牌保护的订单接口回读快照，避免为兼容历史消息而长期保留跨服务同步调用。</p>
 *
 * <p>本类不注入任何 Mapper：所有数据访问都经 {@link SalesProjectionService} 与
 * {@link SalesRankingCacheService}，保证同一模块只有一个数据访问入口。</p>
 */
@Service
public class SalesStatisticsServiceImpl implements SalesStatisticsService {

    /**
     * 累计总榜的周期标识，对应 period_type='ALL' 的 Redis 累计 ZSet。
     */
    private static final String PERIOD_ALL = "ALL";

    /**
     * 当前自然月月榜的周期标识，对应 period_type='MONTH' 的 MySQL 月汇总。
     */
    private static final String PERIOD_MONTH = "MONTH";

    /**
     * 当前自然周周榜的周期标识，对应 period_type='WEEK' 的 MySQL 周汇总。
     */
    private static final String PERIOD_WEEK = "WEEK";

    /**
     * 榜单条数下限，与缓存服务、Mapper LIMIT 的取值范围保持一致。
     */
    private static final int MIN_RANKING_LIMIT = 1;

    /**
     * 榜单条数上限，防止单次请求拉取过多行或放大 Redis Lua 读取结果。
     */
    private static final int MAX_RANKING_LIMIT = 100;

    /**
     * 销量投影读写服务。
     */
    private final SalesProjectionService projectionService;

    /**
     * 累计榜单缓存服务。
     */
    private final SalesRankingCacheService rankingCache;

    /**
     * 订单服务内部快照客户端，仅为旧版 ID-only 消息保留。
     */
    private final OrderSalesInternalClient orders;

    /**
     * 服务间共享内部令牌，调用订单内部接口时通过参数传递。
     */
    private final String internalToken;

    /**
     * 注入本地投影、榜单缓存及仅供历史消息兼容的受保护订单快照客户端。
     */
    public SalesStatisticsServiceImpl(SalesProjectionService projectionService,
                                     SalesRankingCacheService rankingCache,
                                     OrderSalesInternalClient orders,
                                     @Value("${internal.scope.token}") String internalToken) {
        this.projectionService = projectionService;
        this.rankingCache = rankingCache;
        this.orders = orders;
        this.internalToken = internalToken;
    }

    /**
     * 查询销量榜：先统一校验条数范围与周期，再按周期路由到累计缓存或月汇总读取。
     *
     * <p>周期为空时按总榜处理，兼容不传 period 的旧客户端；大小写与首尾空白在此归一化，
     * 非法周期直接返回 400，不静默降级为总榜，避免前端选错榜单却拿到另一份数据。</p>
     */
    @Override
    public SalesRankingVO listRanking(int limit, String period) {
        if (limit < MIN_RANKING_LIMIT || limit > MAX_RANKING_LIMIT) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "榜单数量应在 1 到 100 之间");
        }
        String normalized = period == null || period.isBlank()
                ? PERIOD_ALL : period.trim().toUpperCase(Locale.ROOT);
        if (PERIOD_ALL.equals(normalized)) {
            // 总榜读 Redis 累计 ZSet；缓存缺失或版本落后时由缓存服务在锁内从 MySQL 重建。
            return rankingCache.list(limit);
        }
        if (PERIOD_MONTH.equals(normalized)) {
            // 月榜直接读 MySQL 当前自然月汇总，月份由投影服务按 Asia/Shanghai 计算，不接受客户端指定。
            return projectionService.listMonthlyRanking(limit);
        }
        if (PERIOD_WEEK.equals(normalized)) {
            // 周榜直接读 MySQL 当前 ISO 自然周汇总（周一至周日），跨周由服务端计算的周期键自动隔离。
            return projectionService.listWeeklyRanking(limit);
        }
        throw new BusinessException(CommonErrorCode.BAD_REQUEST, "榜单周期仅支持 ALL、MONTH 或 WEEK");
    }

    /**
     * 消费已支付订单并持久化其事实与汇总，再更新可重建的 Redis ZSet。
     *
     * <p>顺序不可颠倒：先写 MySQL 并拿到版本号，事务提交后才更新 Redis。Redis 更新失败会让
     * 异常向外传播触发 Broker 重投，届时事件幂等判重保证汇总不会被重复累加。</p>
     *
     * <p>只有 V3 事件自带金额；V1/V2 历史消息统一回读订单快照补齐金额，避免以 0 写入而
     * 污染经营报表。回读失败直接抛错交由 MQ 重试，不能把缺失金额当作有效事实确认。</p>
     *
     * @param event RocketMQ 收到的 V1、V2 或 V3 事件
     * @throws RuntimeException MySQL、Redis 或订单兼容读取失败时必须向上抛出，让 Broker 重试
     */
    @Override
    public void consume(SalesPaidEvent event) {
        if (event == null || !event.valid()) throw new IllegalArgumentException("销量事件格式不正确");
        if (event.version() == 1 && projectionService.alreadyRecorded(event.eventId())) {
            // 历史迁移已先写入事实和汇总；跳过老队列重放，后续榜单缺失时由 MySQL 全量重建。
            return;
        }
        // V3 与 V4 事件自带金额快照，直接使用消息内容；V1/V2 历史消息才回读订单快照。
        OrderPaidSalesSnapshotVO snapshot = event.version() >= 3 ? event.snapshot() : readLegacySnapshot(event.orderId());
        long version = projectionService.record(event, snapshot);
        rankingCache.apply(event, snapshot, version);
    }

    /**
     * 首页批量读取所有窗口当前自然月总份数，数据访问全部下沉到投影服务。
     */
    @Override
    public WindowMonthlySalesVO listWindowMonthlySales() {
        return projectionService.listWindowMonthlySales();
    }

    /**
     * 点餐页读取单个窗口总月售与菜品月售，窗口编号边界校验由投影服务负责。
     */
    @Override
    public WindowProductMonthlySalesVO getWindowMonthlySales(Long windowId) {
        return projectionService.getWindowMonthlySales(windowId);
    }

    /**
     * 仅为旧版 ID-only/V2 消息回读订单快照；任何服务不可用或响应缺失都抛错，不能确认丢弃事件。
     */
    private OrderPaidSalesSnapshotVO readLegacySnapshot(Long orderId) {
        ApiResponse<OrderPaidSalesSnapshotVO> response = orders.getPaidSalesSnapshot(orderId, internalToken);
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode()) || response.getData() == null) {
            throw new IllegalStateException("旧版销量消息无法从订单服务读取支付快照");
        }
        return response.getData();
    }
}
