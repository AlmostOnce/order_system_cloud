package com.hbue.ordering.statistics.service;

import com.hbue.ordering.statistics.messaging.FavoriteStatisticsMessage;

import java.time.LocalDateTime;

/**
 * 收藏事件与历史快照的统计投影写入服务。
 *
 * <p>实时 MQ 消费与启动历史回填共用本服务：先按用户编号计算 HMAC 哈希，
 * 再在同一本地事务中写入不可变事件事实与版本保护的状态投影，保证两条链路并发重入仍幂等。</p>
 */
public interface FavoriteProjectionService {

    /**
     * 投影一条实时或回放得到的收藏变更事件。
     *
     * <p>仅处理 PRODUCT 菜品收藏；同一事件重复投递时吸收，重复键携带不同载荷时抛异常回滚，
     * 由 MQ 重试/死信或回填重试处理。</p>
     *
     * @param event 已通过格式校验的收藏事件
     */
    void applyEvent(FavoriteStatisticsMessage event);

    /**
     * 投影一条当前有效收藏关系快照（用于补齐 V12 outbox 上线前的老收藏）。
     *
     * <p>老收藏 sourceVersion=0 只写入状态表贡献总榜，不伪造事件事实进入月/周新增；
     * 已有更高版本状态行时由版本保护忽略。</p>
     *
     * @param userId        用户内部编号，仅用于计算哈希
     * @param targetType    PRODUCT 或 WINDOW
     * @param targetId      菜品或窗口编号
     * @param sourceVersion 该关系最新可见发件箱编号，无事件时为 0
     * @param active        快照接口只返回当前有效关系，必须为 true
     * @param changedAt     关系创建时间，作为无事件老收藏的状态时间
     */
    void applySnapshot(Long userId, String targetType, Long targetId, Long sourceVersion,
                       Boolean active, LocalDateTime changedAt);
}
