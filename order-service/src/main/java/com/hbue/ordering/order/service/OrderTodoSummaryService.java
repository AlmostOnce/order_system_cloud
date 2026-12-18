package com.hbue.ordering.order.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.vo.OrderQueueSummaryVO;
import com.hbue.ordering.order.vo.RefundQueueSummaryVO;

/**
 * 工作台待办计数服务。
 *
 * <p>只返回计数，不返回订单或退款明细，供运营工作台的待办指标卡使用。
 * 计数口径必须与对应队列页一致：同一个数字点进列表后能看到同量的待处理记录。
 * 数据范围不由客户端传入，全部按操作者在 user-service 的范围快照解析。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public interface OrderTodoSummaryService extends IService<OrderDO> {

    /**
     * 统计档口订单待办。
     *
     * <p>只统计已支付、制作中、待取货三种履约中的状态；已完成、已取消与
     * 已退款不计入。传入 {@code windowId} 时校验该档口在操作者范围内，
     * 不传时汇总操作者全部授权档口。</p>
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @param windowId   目标档口；null 表示汇总全部授权档口
     * @return 按状态拆分的订单计数
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、档口越权或范围解析失败时抛出
     */
    OrderQueueSummaryVO orderQueueSummary(Long operatorId, Long windowId);

    /**
     * 统计退款待办。
     *
     * <p>与退款管理队列的角色口径一致：档口负责人统计待审批（PENDING），
     * 餐厅经理与总经理统计争议（APPEALED）；总经理持有全平台范围时统计
     * 全平台，否则只统计授权档口。</p>
     *
     * @param operatorId 操作者用户 ID，来自已验签 JWT
     * @param manager    是否为餐厅经理或总经理
     * @param general    是否为总经理
     * @return 待审批与争议退款计数
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效或范围解析失败时抛出
     */
    RefundQueueSummaryVO refundQueueSummary(Long operatorId, boolean manager, boolean general);
}
