package com.hbue.ordering.stock.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.stock.model.StockDO;
import com.hbue.ordering.stock.api.dto.StockAdminAdjustRequest;
import com.hbue.ordering.stock.api.dto.StockBatchQueryRequest;
import com.hbue.ordering.stock.api.dto.StockDeductRequest;
import com.hbue.ordering.stock.api.dto.StockRestoreRequest;
import com.hbue.ordering.stock.api.vo.StockVO;

import java.util.List;

/**
 * 库存业务服务。
 *
 * <p>对外只服务于内部调用：下单时扣减、取消/退款时回补、按档口菜品查询快照。
 * 所有写操作都在数据库事务内完成，并保证「同一业务单据同一菜品只生效一次」。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-10-19
 */
public interface StockService extends IService<StockDO> {

    /**
     * 通过一次数据库查询复核推荐候选，最多50个不同档口菜品组合；内部调用同样校验边界。
     * 缺失或逻辑删除的库存不返回，零库存行仍返回；此快照不构成下单库存保证。
     *
     * @param request 有界、非空且编号有效的复核请求
     * @return 现存有效库存的数据库快照，不访问Redis预扣缓存
     */
    List<StockVO> getBatchStocks(StockBatchQueryRequest request);

    /**
     * 批量读取窗口当前库存；无库存记录时返回空列表。
     */
    List<StockVO> getWindowStocks(Long windowId);

    /**
     * 扣减库存。
     *
     * <p>流程为：定位库存记录 → 幂等预检 → Redis 原子预扣 → 加行锁写流水并乐观锁扣减。
     * 任意一行失败都抛出异常让调用方回滚，绝不允许部分扣减被当作成功。</p>
     *
     * @param request 扣减请求（订单号、档口、菜品明细）
     * @throws com.hbue.ordering.common.core.exception.BusinessException 库存不足、无库存记录或并发冲突时抛出
     */
    void deduct(StockDeductRequest request);

    /**
     * 回补库存。
     *
     * <p>只允许回补「确实扣减过」的订单菜品，且同一单据同一菜品只回补一次。</p>
     *
     * @param request 回补请求（订单号、档口、菜品明细）
     * @throws com.hbue.ordering.common.core.exception.BusinessException 无对应扣减记录或库存记录缺失时抛出
     */
    void restore(StockRestoreRequest request);

    /**
     * 查询指定档口菜品的库存快照。
     *
     * @param windowId  档口 ID
     * @param productId 菜品 ID
     * @return 库存视图；无库存记录时返回 null
     */
    StockVO getStock(Long windowId, Long productId);

    /**
     * 管理端调整指定档口菜品的可售库存。
     *
     * <p>调用方已完成管理角色与窗口范围校验；本方法仍在数据库事务内通过行锁串行化调整，
     * 校验最终数量不小于 0，写入 {@code ADMIN_ADJUST} 流水并发布变更事件。
     * 同一库存行上相同 {@code requestId} 重复提交返回首次调整结果，不重复写流水。</p>
     *
     * @param windowId  档口 ID
     * @param productId 菜品 ID
     * @param request   调整方式、数量、原因、幂等键与操作者
     * @return 调整后的库存视图
     * @throws com.hbue.ordering.common.core.exception.BusinessException 参数非法、数量为负或并发冲突时抛出
     */
    StockVO adjust(Long windowId, Long productId, StockAdminAdjustRequest request);
}
