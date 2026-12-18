package com.hbue.ordering.order.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.order.enums.OrderStatus;
import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.mapper.OrderRefundMapper;
import com.hbue.ordering.order.model.StatusCountDO;
import com.hbue.ordering.order.scope.OrderWindowScopeResolver;
import com.hbue.ordering.order.service.OrderTodoSummaryService;
import com.hbue.ordering.order.vo.OrderQueueSummaryVO;
import com.hbue.ordering.order.vo.RefundQueueSummaryVO;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台待办计数实现。
 *
 * <p>范围解析交给 {@link OrderWindowScopeResolver}：全平台范围统计所有档口，
 * 其余角色先合并直接授权档口与餐厅展开后的档口，再在数据库端按
 * {@code window_id} 收敛。这样即使账号数量或订单量增长，响应体仍然只有
 * 几个计数，不会把明细带回前端。</p>
 *
 * <p>所有查询只读、无事务；范围查询失败会向上抛出 503，不会把失败降级为 0，
 * 因为 0 会被误读成「没有待办」。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Service
public class OrderTodoSummaryServiceImpl extends ServiceImpl<OrderMapper, OrderDO> implements OrderTodoSummaryService {

    /**
     * 退款待审批状态：档口负责人处理。
     */
    private static final String REFUND_PENDING = "PENDING";

    /**
     * 退款争议状态：餐厅经理与总经理处理。
     */
    private static final String REFUND_APPEALED = "APPEALED";

    /**
     * 订单待办状态：已支付、制作中、待取货。
     *
     * <p>顺序与响应字段一一对应，调整顺序时必须同步调整映射。</p>
     */
    private static final List<String> ORDER_TODO_STATUSES = List.of(
            OrderStatus.PAID.getLabel(),
            OrderStatus.PREPARING.getLabel(),
            OrderStatus.WAITING_FOR_PICKUP.getLabel()
    );

    /**
     * 订单数据访问接口。
     */
    private final OrderMapper orderMapper;

    /**
     * 退款数据访问接口。
     */
    private final OrderRefundMapper refundMapper;

    /**
     * 数据范围判定服务，用于单档口越权校验。
     */
    private final DataScopeService dataScopeService;

    /**
     * 档口范围解析组件。
     */
    private final OrderWindowScopeResolver windowScopeResolver;

    /**
     * 创建工作台待办计数实现。
     *
     * @param orderMapper          订单数据访问接口
     * @param refundMapper         退款数据访问接口
     * @param dataScopeService     数据范围判定服务
     * @param windowScopeResolver  档口范围解析组件
     */
    public OrderTodoSummaryServiceImpl(
            OrderMapper orderMapper,
            OrderRefundMapper refundMapper,
            DataScopeService dataScopeService,
            OrderWindowScopeResolver windowScopeResolver
    ) {
        this.orderMapper = orderMapper;
        this.refundMapper = refundMapper;
        this.dataScopeService = dataScopeService;
        this.windowScopeResolver = windowScopeResolver;
    }

    /**
     * 统计档口订单待办。
     *
     * @param operatorId 操作者用户 ID
     * @param windowId   目标档口；null 表示汇总全部授权档口
     * @return 按状态拆分的订单计数
     */
    @Override
    public OrderQueueSummaryVO orderQueueSummary(Long operatorId, Long windowId) {
        requireOperator(operatorId);

        List<Long> windowIds;
        if (windowId != null) {
            // 单档口查询与队列接口使用同一判定：越权与不存在统一按 404 隐藏。
            if (windowId <= 0 || !dataScopeService.canAccessWindow(operatorId, windowId)) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "订单队列不存在");
            }
            windowIds = List.of(windowId);
        } else {
            OrderWindowScopeResolver.WindowScope scope =
                    windowScopeResolver.resolve(operatorId);
            if (!scope.platform() && scope.windowIds().isEmpty()) {
                return new OrderQueueSummaryVO(null, 0, 0, 0);
            }
            // null 表示不限档口，仅全平台范围会出现。
            windowIds = scope.platform() ? null : scope.windowIds();
        }

        Map<String, Long> counts = countByStatus(
                orderMapper.countByStatusesAndWindows(windowIds, ORDER_TODO_STATUSES)
        );
        return new OrderQueueSummaryVO(
                windowId,
                counts.getOrDefault(OrderStatus.PAID.getLabel(), 0L),
                counts.getOrDefault(OrderStatus.PREPARING.getLabel(), 0L),
                counts.getOrDefault(OrderStatus.WAITING_FOR_PICKUP.getLabel(), 0L)
        );
    }

    /**
     * 统计退款待办。
     *
     * @param operatorId 操作者用户 ID
     * @param manager    是否为餐厅经理或总经理
     * @param general    是否为总经理
     * @return 待审批与争议退款计数
     */
    @Override
    public RefundQueueSummaryVO refundQueueSummary(
            Long operatorId,
            boolean manager,
            boolean general
    ) {
        requireOperator(operatorId);

        OrderWindowScopeResolver.WindowScope scope =
                windowScopeResolver.resolve(operatorId);
        // 只有总经理同时持有全平台范围时才不按档口过滤，与退款队列一致。
        List<Long> windowIds = general && scope.platform()
                ? null
                : scope.windowIds();
        if (windowIds != null && windowIds.isEmpty()) {
            return new RefundQueueSummaryVO(0, 0);
        }

        // 档口负责人只处理待审批，经理与总经理只处理争议，字段不会同时有值。
        String status = manager ? REFUND_APPEALED : REFUND_PENDING;
        long count = countByStatus(
                refundMapper.countByStatusesAndWindows(
                        windowIds,
                        List.of(status)
                )
        ).getOrDefault(status, 0L);
        return manager
                ? new RefundQueueSummaryVO(0, count)
                : new RefundQueueSummaryVO(count, 0);
    }

    /**
     * 校验操作者身份存在。
     *
     * @param operatorId 操作者用户 ID
     */
    private void requireOperator(Long operatorId) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
    }

    /**
     * 把按状态分组的计数行转换为映射。
     *
     * @param rows 数据库计数行，可能为空
     * @return 状态到数量的映射
     */
    private Map<String, Long> countByStatus(List<StatusCountDO> rows) {
        Map<String, Long> counts = new HashMap<>();
        if (rows == null) {
            return counts;
        }
        for (StatusCountDO row : rows) {
            if (row.getStatus() != null) {
                counts.put(
                        row.getStatus(),
                        row.getTotal() == null ? 0L : row.getTotal()
                );
            }
        }
        return counts;
    }
}
