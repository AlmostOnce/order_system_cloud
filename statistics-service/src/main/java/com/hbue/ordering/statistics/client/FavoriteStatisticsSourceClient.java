package com.hbue.ordering.statistics.client;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 统计服务收藏榜历史回填使用的用户服务内部只读客户端。
 *
 * <p>两个接口都受 {@code X-Internal-Token} 保护、网关不转发；调用方不得把失败当作空数据，
 * 任何非成功响应都应抛出异常触发回填退避重试，避免把不完整历史标记为已回填。</p>
 */
@FeignClient(name = "user-service", contextId = "statisticsFavoriteSourceClient")
public interface FavoriteStatisticsSourceClient {

    /**
     * 按发件箱编号游标读取一页历史收藏事件。
     *
     * @param token     项目内部共享令牌
     * @param afterId   上一页末条编号，首屏传 0
     * @param watermark 首屏省略（由用户服务捕获上界），后续原样传回
     * @param limit     每页条数，1 至 500
     * @return 固定上界内的一页事件
     */
    @GetMapping("/internal/users/favorite-events")
    ApiResponse<FavoriteEventExportPage> events(
            @RequestHeader("X-Internal-Token") String token,
            @RequestParam("afterId") long afterId,
            @RequestParam(value = "watermark", required = false) Long watermark,
            @RequestParam("limit") int limit);

    /**
     * 按收藏编号游标读取一页当前有效收藏关系快照。
     *
     * @param token           项目内部共享令牌
     * @param afterFavoriteId 上一页末尾收藏编号，首屏传 0
     * @param watermark       首屏省略、后续原样传回的收藏编号上界
     * @param limit           每页条数，1 至 100
     * @return 当前有效收藏关系及逐关系版本
     */
    @GetMapping("/internal/users/recommendations/favorites")
    ApiResponse<FavoriteSnapshotPage> favorites(
            @RequestHeader("X-Internal-Token") String token,
            @RequestParam("afterFavoriteId") long afterFavoriteId,
            @RequestParam(value = "watermark", required = false) Long watermark,
            @RequestParam("limit") int limit);

    /**
     * 收藏事件导出分页响应，字段与 user-service 内部 VO 对齐。
     *
     * @param watermark 首屏捕获的发件箱编号上界
     * @param items     当前页事件
     * @param nextCursor 下一页游标；无下一页为空
     * @param hasMore   是否还有下一页
     */
    record FavoriteEventExportPage(long watermark, List<EventItem> items, Long nextCursor, boolean hasMore) {
        /**
         * 单条收藏事件。
         *
         * @param id         发件箱自增编号
         * @param userId     用户内部编号，仅用于计算哈希
         * @param targetType PRODUCT 或 WINDOW
         * @param targetId   菜品或窗口编号
         * @param active     true 收藏、false 取消
         * @param changedAt  变更时间
         */
        public record EventItem(Long id, Long userId, String targetType, Long targetId,
                                Boolean active, LocalDateTime changedAt) {
        }
    }

    /**
     * 当前有效收藏快照分页响应，字段与 user-service 内部 VO 对齐。
     *
     * @param watermark               首屏收藏编号上界
     * @param observedOutboxWatermark 观测用最大发件箱编号，不参与过滤
     * @param items                   当前页有效收藏关系
     * @param nextCursor              下一页游标；无下一页为空
     * @param hasMore                 是否还有下一页
     */
    record FavoriteSnapshotPage(long watermark, Long observedOutboxWatermark, List<FavoriteItem> items,
                                Long nextCursor, boolean hasMore) {
        /**
         * 单条当前有效收藏关系。
         *
         * @param favoriteId    收藏关系编号，仅作游标
         * @param userId        用户内部编号，仅用于计算哈希
         * @param targetType    PRODUCT 或 WINDOW
         * @param targetId      菜品或窗口编号
         * @param active        固定为 true
         * @param createdAt     关系创建时间
         * @param sourceVersion 该关系最新可见发件箱编号，无事件时为 0
         */
        public record FavoriteItem(Long favoriteId, Long userId, String targetType, Long targetId,
                                   Boolean active, LocalDateTime createdAt, Long sourceVersion) {
        }
    }
}
