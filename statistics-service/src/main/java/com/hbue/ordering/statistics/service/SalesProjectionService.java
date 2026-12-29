package com.hbue.ordering.statistics.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.statistics.model.SalesEventDO;
import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;
import com.hbue.ordering.statistics.messaging.SalesPaidEvent;
import com.hbue.ordering.statistics.vo.SalesRankingVO;
import com.hbue.ordering.statistics.vo.WindowMonthlySalesVO;
import com.hbue.ordering.statistics.vo.WindowProductMonthlySalesVO;

/**
 * 销量投影的读写边界。
 *
 * <p>写侧负责在 statistics_db 内原子保存事件事实、订单菜品明细与累计/月度汇总；读侧负责把
 * 已落库的月度汇总装配成学生端视图。把读写都收在同一接口内，是为了让 HTTP 查询和 MQ 消费
 * 共享同一份"哪个库、哪张表才是权威"的约定，调用方不再直接接触 Mapper。</p>
 *
 * <p>跨实例幂等由数据库唯一键负责：重复消息必须与既有快照一致，否则抛出异常交由 MQ 重试和
 * 死信排查，不能把不同业务载荷误当成正常重复而静默吞掉。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface SalesProjectionService extends IService<SalesEventDO> {

    /**
     * 判断稳定事件键是否已通过历史迁移或先前消费写入。
     *
     * <p>仅用于旧版 V1 消息的快速短路：命中即可跳过订单快照回读，未命中才继续走正常流程。</p>
     *
     * @param eventId 由订单号派生的稳定事件键
     * @return 已存在返回 true
     */
    boolean alreadyRecorded(String eventId);

    /**
     * 原子持久化已支付快照，并返回提交后的 MySQL 投影版本。
     *
     * @param event    RocketMQ 上收到的事件版本
     * @param snapshot 已由 V3 消息携带，或由 V1/V2 消息经订单内部接口补齐的购买事实（含应付金额）
     * @return 当前权威投影版本，重复投递不会递增该值
     */
    long record(SalesPaidEvent event, OrderPaidSalesSnapshotVO snapshot);

    /**
     * 查询所有窗口当前自然月的总份数。
     *
     * <p>供首页一次性批量读取，避免客户端对每个窗口各发一次请求。</p>
     *
     * @return 窗口编号到月销量的映射视图
     */
    WindowMonthlySalesVO listWindowMonthlySales();

    /**
     * 查询单个窗口的自然月总份数及其菜品月销量。
     *
     * <p>月份以支付时刻归属，由部署时区固定为 Asia/Shanghai 计算，避免主机默认时区变化导致跨月错位。</p>
     *
     * @param windowId 窗口编号，必须为正数
     * @return 窗口与菜品月销量视图
     */
    WindowProductMonthlySalesVO getWindowMonthlySales(Long windowId);

    /**
     * 查询当前自然月全站菜品销量榜（月榜）。
     *
     * <p>月榜与累计总榜共用 {@link SalesRankingVO} 响应结构，但数据来源不同：总榜读 Redis ZSet
     * 缓存，月榜直接读 MySQL 的 MONTH 权威汇总，避免为每月榜单额外维护一份易失真的缓存。
     * 月份固定按 Asia/Shanghai 计算，跨月后旧月份数据自然不再进入榜单。</p>
     *
     * @param limit 返回条数上限，调用方已保证在 1 到 100 之间
     * @return 按当月已支付份数降序排列的榜单；当月无销量时 items 为空列表
     */
    SalesRankingVO listMonthlyRanking(int limit);

    /**
     * 查询当前 ISO 自然周全站菜品销量榜（周榜，周一至周日）。
     *
     * <p>与月榜一致直接读 MySQL 的 WEEK 权威汇总，周期归属按支付时间计算，时区固定为 Asia/Shanghai，
     * 跨周后旧周数据自动退出榜单；不要求客户端传起止日期，避免不同客户端时区造成周期不一致。</p>
     *
     * @param limit 返回条数上限，调用方已保证在 1 到 100 之间
     * @return 按当周已支付份数降序排列的榜单；当周无销量时 items 为空列表
     */
    SalesRankingVO listWeeklyRanking(int limit);
}
