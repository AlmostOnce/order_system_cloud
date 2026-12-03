package com.hbue.ordering.order.model;

import lombok.Data;

/**
 * 按状态分组的计数行。
 *
 * <p>订单队列与退款队列的待办汇总共用：数据库按状态分组返回计数，
 * 业务层再映射成接口字段。该对象不对外返回，也不包含订单或退款明细。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
public class StatusCountDO {

    /**
     * 状态值：订单使用中文状态，退款使用英文状态编码。
     */
    private String status;

    /**
     * 该状态下的记录数。
     */
    private Long total;
}
