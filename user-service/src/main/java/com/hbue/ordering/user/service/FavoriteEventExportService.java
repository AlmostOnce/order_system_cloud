package com.hbue.ordering.user.service;

import com.hbue.ordering.user.vo.FavoriteEventExportPageVO;

/**
 * 收藏事件发件箱历史回填只读导出服务。
 *
 * <p>仅面向受内部令牌保护的统计服务回填使用，提供有界游标分页与首屏固定上界；
 * 不提供任何写入、删除或跨库查询能力。</p>
 */
public interface FavoriteEventExportService {
    /**
     * 按发件箱编号递增读取一页历史收藏事件。
     *
     * @param afterId   上一页末条编号，首屏传 0
     * @param watermark 首屏省略（由服务端捕获当前最大编号），后续页必须原样传回
     * @param limit     每页条数，范围 1 至 500
     * @return 固定上界内的一页事件及下一页游标
     */
    FavoriteEventExportPageVO list(long afterId, Long watermark, int limit);
}
