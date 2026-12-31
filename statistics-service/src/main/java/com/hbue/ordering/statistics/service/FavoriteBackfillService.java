package com.hbue.ordering.statistics.service;

/**
 * 收藏榜历史回填服务。
 *
 * <p>服务启动就绪后在后台线程执行：先从用户服务发件箱回放历史事件，再补齐当前有效收藏快照，
 * 全程按页提交事务并持久化进度，可中断续跑；失败按指数退避重试，不阻塞服务启动与健康检查。</p>
 */
public interface FavoriteBackfillService {

    /**
     * 执行一轮完整回填直到完成（若已完成则立即返回）。
     *
     * <p>阶段一按发件箱编号游标回放历史事件；阶段二用当前有效收藏快照补齐无事件老收藏；
     * 阶段三写入完成标记。任一步骤失败抛出异常，由后台循环退避重试。</p>
     *
     * @return true 表示全量回填已完成
     */
    boolean runBackfillOnce();
}
