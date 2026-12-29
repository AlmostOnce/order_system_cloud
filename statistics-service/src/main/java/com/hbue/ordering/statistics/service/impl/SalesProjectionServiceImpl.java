package com.hbue.ordering.statistics.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;
import com.hbue.ordering.statistics.mapper.SalesProjectionMapper;
import com.hbue.ordering.statistics.messaging.SalesPaidEvent;
import com.hbue.ordering.statistics.model.SalesEventDO;
import com.hbue.ordering.statistics.model.SalesEventItemDO;
import com.hbue.ordering.statistics.model.SalesProductTotalDO;
import com.hbue.ordering.statistics.model.SalesWindowTotalDO;
import com.hbue.ordering.statistics.service.SalesProjectionService;
import com.hbue.ordering.statistics.vo.SalesRankingVO;
import com.hbue.ordering.statistics.vo.WindowMonthlySalesVO;
import com.hbue.ordering.statistics.vo.WindowProductMonthlySalesVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 销量投影的实现：MySQL 事实与汇总的唯一写入口，同时承载月度汇总的读取装配。
 *
 * <p>数据库唯一键负责跨实例幂等；仅首次插入事件时增加汇总。重复消息必须与既有快照一致，
 * 否则抛出异常交由 MQ 重试和死信排查，避免把不同业务载荷误当成正常重复。</p>
 *
 * <p>读取方法放在本类而不是编排层，是为了让"投影数据只能经投影服务访问"这条边界成立：
 * 编排层不再直接注入 Mapper，避免同一模块出现第二个数据访问入口。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 */
@Service
public class SalesProjectionServiceImpl
        extends ServiceImpl<SalesProjectionMapper, SalesEventDO>
        implements SalesProjectionService {

    /**
     * 累计（全时段）汇总的周期类型标识，与写入时的 period_type 列取值保持一致。
     */
    private static final String ALL_PERIOD = "ALL";

    /**
     * 累计（全时段）汇总的周期键，与 ALL_PERIOD 配对使用。
     */
    private static final String ALL_KEY = "ALLTIME";

    /**
     * 自然月汇总周期类型，与现有月售读模型共用。
     */
    private static final String MONTH_PERIOD = "MONTH";

    /**
     * ISO 自然周汇总周期类型，供学生端周榜读取；周一至周日为一个自然周。
     */
    private static final String WEEK_PERIOD = "WEEK";

    /**
     * Redis 整数字符串可精确表示的上限；超过该值再累加会丢精度，必须在写入前拒绝。
     */
    private static final long MAX_EXACT_REDIS_INTEGER = 9_007_199_254_740_991L;

    /**
     * 业务月份归属时区；固定为东八区，避免容器默认时区变化导致跨月错位。
     */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 只访问 statistics_db 的数据访问对象。
     */
    private final SalesProjectionMapper mapper;

    /**
     * 管理端报表短时缓存，用于在支付事实提交后使报表缓存失效。
     */
    private final AdminReportCacheService reportCache;

    /**
     * 注入只负责本地 MySQL 的 Mapper；Redis 更新由榜单缓存服务在事务提交后执行。
     *
     * @param mapper      销量事实与汇总的数据访问对象
     * @param reportCache 管理端报表短时缓存
     */
    public SalesProjectionServiceImpl(SalesProjectionMapper mapper, AdminReportCacheService reportCache) {
        this.mapper = mapper;
        this.reportCache = reportCache;
    }

    /**
     * 查询稳定事件键是否已通过历史迁移或先前消费写入，用于跳过无需再查订单的旧消息。
     */
    @Override
    public boolean alreadyRecorded(String eventId) {
        return mapper.selectEvent(eventId) != null;
    }

    /**
     * 原子持久化已支付快照，并返回提交后的 MySQL 投影版本。
     *
     * <p>事务边界覆盖事件头、明细、窗口汇总、菜品汇总与版本递增五步，任一步失败整体回滚，
     * 保证 MySQL 中永不出现"有事件头但汇总缺行"的中间态。</p>
     */
    @Override
    @Transactional
    public long record(SalesPaidEvent event, OrderPaidSalesSnapshotVO snapshot) {
        validateSnapshot(event, snapshot);
        String monthKey = YearMonth.from(snapshot.paidAt()).toString();
        // 周汇总按支付时间的 ISO 自然周归属，与月汇总共用同一本地事务写入。
        String weekKey = weekKey(snapshot.paidAt());
        SalesEventDO header = new SalesEventDO();
        header.setEventId(event.eventId());
        header.setOrderId(snapshot.orderId());
        header.setWindowId(snapshot.windowId());
        header.setPaidAt(snapshot.paidAt());
        header.setEventVersion(event.version());
        // 金额与支付时间同源写入，保证报表销售额不依赖消费侧的二次推断。
        header.setPayableAmount(snapshot.payableAmount());
        // 渠道快照来自 V4 事件；历史 V3 事件为空，迁移回填后历史行可能已有值，校验时按兼容规则处理。
        header.setChannelCode(snapshot.channelCode());

        if (mapper.insertEventIfAbsent(header) == 1) {
            List<SalesEventItemDO> details = toRows(event.eventId(), snapshot.items());
            if (mapper.insertEventItems(details) != details.size()) {
                throw new IllegalStateException("销量事件明细未完整保存，事务必须回滚");
            }
            addTotals(snapshot.windowId(), monthKey, weekKey, details);
            if (mapper.incrementProjectionVersion() != 1) {
                throw new IllegalStateException("销量投影版本行缺失，事务必须回滚");
            }
        } else {
            // 唯一键冲突本身不能证明消息是安全重放；对比支付时间、窗口及逐行快照后才允许确认。
            verifyDuplicate(header, toRows(event.eventId(), snapshot.items()));
        }

        Long version = mapper.selectProjectionVersion();
        if (version == null || version < 0) throw new IllegalStateException("销量投影版本不可读取");
        // 支付事实变化后让管理端报表缓存失效；注册在事务提交后执行，避免提交前旧数据写入新版本键。
        reportCache.invalidateAfterCommit();
        return version;
    }

    /**
     * 批量读取所有窗口当前自然月的总份数。
     *
     * <p>只读本地汇总表，不跨服务调用；没有销量的窗口不会出现在结果中，由前端自行补零。</p>
     */
    @Override
    public WindowMonthlySalesVO listWindowMonthlySales() {
        String month = currentMonthKey();
        List<SalesWindowTotalDO> rows = mapper.selectMonthlyWindowTotals(month);
        List<WindowMonthlySalesVO.Item> items = new ArrayList<>();
        if (rows != null) {
            for (SalesWindowTotalDO row : rows) {
                items.add(new WindowMonthlySalesVO.Item(row.getWindowId(), row.getPaidQuantity()));
            }
        }
        return new WindowMonthlySalesVO(items);
    }

    /**
     * 读取单个窗口的自然月总份数及其菜品月销量。
     *
     * <p>窗口编号在读取边界校验，非法值直接返回 400，避免生成全表扫描条件。</p>
     */
    @Override
    public WindowProductMonthlySalesVO getWindowMonthlySales(Long windowId) {
        if (windowId == null || windowId <= 0) throw new BusinessException(CommonErrorCode.BAD_REQUEST, "窗口编号无效");
        String month = currentMonthKey();
        SalesWindowTotalDO window = mapper.selectMonthlyWindowTotal(month, windowId);
        long windowSales = window == null ? 0 : window.getPaidQuantity();
        List<SalesProductTotalDO> rows = mapper.selectMonthlyProductTotals(month, windowId);
        List<WindowProductMonthlySalesVO.ProductItem> products = new ArrayList<>();
        if (rows != null) {
            for (SalesProductTotalDO row : rows) {
                products.add(new WindowProductMonthlySalesVO.ProductItem(row.getProductId(), row.getPaidQuantity()));
            }
        }
        return new WindowProductMonthlySalesVO(windowId, windowSales, products);
    }

    /**
     * 读取当前自然月全站菜品销量榜（月榜）。
     */
    @Override
    public SalesRankingVO listMonthlyRanking(int limit) {
        return listPeriodRanking(MONTH_PERIOD, currentMonthKey(), limit);
    }

    /**
     * 读取当前 ISO 自然周全站菜品销量榜（周榜，周一至周日）。
     */
    @Override
    public SalesRankingVO listWeeklyRanking(int limit) {
        return listPeriodRanking(WEEK_PERIOD, currentWeekKey(), limit);
    }

    /**
     * 周期榜单通用读取：月榜和周榜共用同一套 MySQL 汇总表与排序规则。
     *
     * <p>直接读 MySQL 权威周期汇总而不读 Redis：汇总表按 (period_type, period_key) 建有索引，
     * 只扫描当期行，且支付事实事务提交后立即可见，跨月/跨周时按服务端计算的当期键自动切换，
     * 不需要维护额外的周期 ZSet 缓存与重建链路。周期归属固定为 Asia/Shanghai，客户端不能指定历史周期。</p>
     *
     * <p>名次按查询顺序从 1 连续编号；份数相同时 Mapper 已按菜品、窗口编号兜底排序，保证同名次
     * 顺序稳定。updatedAt 取本次返回行中最晚的汇总更新时间，空榜时使用当前时间，保证字段非空。</p>
     */
    private SalesRankingVO listPeriodRanking(String periodType, String periodKey, int limit) {
        List<SalesProductTotalDO> rows = mapper.selectPeriodRankedProductTotals(periodType, periodKey, limit);
        List<SalesRankingVO.Item> items = new ArrayList<>();
        LocalDateTime latest = null;
        if (rows != null) {
            for (SalesProductTotalDO row : rows) {
                // 防御性跳过无效行：查询已过滤零销量，这里避免脏数据或空值进入榜单造成名次断层。
                if (row == null || row.getPaidQuantity() == null || row.getPaidQuantity() <= 0) continue;
                items.add(new SalesRankingVO.Item(items.size() + 1, row.getProductId(), row.getWindowId(),
                        row.getProductName(), row.getPaidQuantity()));
                if (row.getUpdatedAt() != null && (latest == null || row.getUpdatedAt().isAfter(latest))) {
                    latest = row.getUpdatedAt();
                }
            }
        }
        // 汇总时间按业务时区转换为 UTC ISO 字符串，与累计总榜 Redis 中记录的 updatedAt 格式保持一致。
        String updatedAt = latest == null ? Instant.now().toString()
                : latest.atZone(BUSINESS_ZONE).toInstant().toString();
        return new SalesRankingVO(updatedAt, items);
    }

    /**
     * 当前月份由部署时区明确固定为 Asia/Shanghai，避免服务主机默认时区变化导致跨月错位。
     */
    private String currentMonthKey() {
        return YearMonth.now(BUSINESS_ZONE).toString();
    }

    /**
     * 当前 ISO 自然周键（格式 YYYY-Www），跨年周由 IsoFields 自动取所属周的年份，例如 2027-01-01 归属 2026-W53。
     * 与迁移脚本中的 MySQL YEARWEEK(paid_at, 3) 口径一一对应。
     */
    private String currentWeekKey() {
        return weekKey(LocalDate.now(BUSINESS_ZONE).atStartOfDay());
    }

    /**
     * 计算指定支付时间所属 ISO 自然周键。
     */
    private String weekKey(LocalDateTime paidAt) {
        int weekBasedYear = paidAt.get(IsoFields.WEEK_BASED_YEAR);
        int week = paidAt.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        return String.format(Locale.ROOT, "%04d-W%02d", weekBasedYear, week);
    }

    /**
     * 把消息明细转换为统计库的事实行，保留每一行的订单明细标识。
     */
    private List<SalesEventItemDO> toRows(String eventId, List<OrderPaidSalesSnapshotVO.Item> items) {
        List<SalesEventItemDO> rows = new ArrayList<>();
        for (OrderPaidSalesSnapshotVO.Item item : items) {
            SalesEventItemDO row = new SalesEventItemDO();
            row.setEventId(eventId);
            row.setItemId(item.itemId());
            row.setProductId(item.productId());
            row.setProductName(item.productName());
            row.setQuantity(item.quantity());
            // 行金额仅 V4 事件携带；历史事件保持 null，由迁移脚本从订单库回填。
            row.setLineAmount(item.lineAmount());
            rows.add(row);
        }
        return rows;
    }

    /**
     * 在同一本地事务中增加 ALL、支付自然月、ISO 自然周三套窗口和菜品汇总。
     *
     * <p>任一周期汇总写入失败都会触发整个事务回滚，保证明细事实与三套汇总同步落库，不会只更新月汇总漏掉周汇总。</p>
     */
    private void addTotals(Long windowId, String monthKey, String weekKey, List<SalesEventItemDO> rows) {
        Map<Long, ProductGroup> products = new HashMap<>();
        long orderQuantity = 0;
        for (SalesEventItemDO row : rows) {
            ProductGroup group = products.computeIfAbsent(row.getProductId(), ignored -> new ProductGroup());
            group.quantity = Math.addExact(group.quantity, row.getQuantity());
            orderQuantity = Math.addExact(orderQuantity, row.getQuantity());
            if (group.latest == null || row.getItemId() > group.latest.getItemId()) group.latest = row;
        }
        if (orderQuantity <= 0 || orderQuantity > MAX_EXACT_REDIS_INTEGER) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单销量超出可统计范围");
        }
        mapper.addWindowTotal(ALL_PERIOD, ALL_KEY, windowId, orderQuantity);
        mapper.addWindowTotal(MONTH_PERIOD, monthKey, windowId, orderQuantity);
        mapper.addWindowTotal(WEEK_PERIOD, weekKey, windowId, orderQuantity);
        for (Map.Entry<Long, ProductGroup> entry : products.entrySet()) {
            ProductGroup group = entry.getValue();
            if (group.quantity > MAX_EXACT_REDIS_INTEGER)
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "菜品销量超出可统计范围");
            SalesEventItemDO latest = group.latest;
            mapper.addProductTotal(ALL_PERIOD, ALL_KEY, windowId, entry.getKey(), latest.getProductName(), latest.getItemId(), group.quantity);
            mapper.addProductTotal(MONTH_PERIOD, monthKey, windowId, entry.getKey(), latest.getProductName(), latest.getItemId(), group.quantity);
            mapper.addProductTotal(WEEK_PERIOD, weekKey, windowId, entry.getKey(), latest.getProductName(), latest.getItemId(), group.quantity);
        }
    }

    /**
     * 验证订单身份、支付时间、金额与所有原始菜品快照；不一致属于数据冲突而不是可吞掉的重复消息。
     */
    private void verifyDuplicate(SalesEventDO incoming, List<SalesEventItemDO> incomingItems) {
        SalesEventDO stored = mapper.selectEvent(incoming.getEventId());
        if (stored == null || !stored.getOrderId().equals(incoming.getOrderId())
                || !stored.getWindowId().equals(incoming.getWindowId()) || !stored.getPaidAt().equals(incoming.getPaidAt())
                // 金额使用数值比较，避免 DECIMAL 返回的标度与消息中的 0.00/0 差异被误判为冲突。
                || stored.getPayableAmount() == null || incoming.getPayableAmount() == null
                || stored.getPayableAmount().compareTo(incoming.getPayableAmount()) != 0) {
            throw new IllegalStateException("同一销量事件键对应了不同支付事实");
        }
        // 渠道兼容规则：旧消息不携带渠道（incoming 为 null）时跳过比较，避免迁移回填后的历史行
        // 与旧消息重放被误判为冲突；新消息携带渠道时必须与已存值一致。
        if (incoming.getChannelCode() != null
                && !incoming.getChannelCode().equals(stored.getChannelCode())) {
            throw new IllegalStateException("同一销量事件键对应了不同支付渠道");
        }
        List<SalesEventItemDO> storedItems = mapper.selectEventItems(incoming.getEventId());
        incomingItems.sort(Comparator.comparing(SalesEventItemDO::getItemId));
        if (storedItems.size() != incomingItems.size())
            throw new IllegalStateException("重复销量消息的订单明细数量不一致");
        for (int i = 0; i < storedItems.size(); i++) {
            SalesEventItemDO left = storedItems.get(i);
            SalesEventItemDO right = incomingItems.get(i);
            if (!left.getItemId().equals(right.getItemId()) || !left.getProductId().equals(right.getProductId())
                    || !left.getProductName().equals(right.getProductName()) || !left.getQuantity().equals(right.getQuantity())) {
                throw new IllegalStateException("重复销量消息的菜品快照不一致");
            }
            // 行金额同样按「旧消息缺省跳过、新消息必须一致」处理，金额用数值比较忽略标度差异。
            if (right.getLineAmount() != null
                    && (left.getLineAmount() == null
                    || left.getLineAmount().compareTo(right.getLineAmount()) != 0)) {
                throw new IllegalStateException("重复销量消息的明细行金额不一致");
            }
        }
    }

    /**
     * 在写入边界检查订单、时间、金额和每条购买明细，拒绝空事实或不稳定事件键。
     */
    private void validateSnapshot(SalesPaidEvent event, OrderPaidSalesSnapshotVO snapshot) {
        if (event == null || !event.valid() || snapshot == null || snapshot.orderId() == null
                || !event.orderId().equals(snapshot.orderId()) || snapshot.paidAt() == null
                || snapshot.windowId() == null || snapshot.windowId() <= 0
                || snapshot.payableAmount() == null || snapshot.payableAmount().signum() < 0
                || snapshot.items() == null || snapshot.items().isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "已支付销量快照不完整");
        }
        if (snapshot.channelCode() != null
                && (snapshot.channelCode().isBlank() || snapshot.channelCode().length() > 32)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "已支付快照的支付渠道格式不正确");
        }
        for (OrderPaidSalesSnapshotVO.Item item : snapshot.items()) {
            if (item == null || item.itemId() == null || item.itemId() <= 0 || item.productId() == null || item.productId() <= 0
                    || item.productName() == null || item.productName().isBlank() || item.productName().length() > 255
                    || item.quantity() == null || item.quantity() <= 0) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "已支付菜品快照格式不正确");
            }
            // 行金额允许缺失（历史事件），但一旦携带就必须为非负金额，负数属于上游事实错误。
            if (item.lineAmount() != null && item.lineAmount().signum() < 0) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "已支付菜品行金额不能为负数");
            }
        }
    }

    /**
     * 同一菜品行的汇总累加器。
     *
     * <p>同一订单可能出现重复菜品行，需要先汇总份数；{@code latest} 保留 itemId 最大的行，
     * 使汇总表里的展示名称总是取最新一次订单明细的名称快照。</p>
     */
    private static final class ProductGroup {

        /**
         * 该菜品在本订单中的总份数。
         */
        private long quantity;

        /**
         * itemId 最大的明细行，用于决定展示名称。
         */
        private SalesEventItemDO latest;
    }
}
