package com.hbue.ordering.statistics.messaging;

import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 收藏变更事件（主题 {@code user-favorite-changed-v1}）的统计侧反序列化契约。
 *
 * <p>事件由用户服务在同一本地事务写入收藏关系与发件箱后异步发布；
 * 本服务使用独立消费组 {@code statistics-favorite-ranking-v1}，与推荐服务消费互不影响。
 * 事件包含用户内部编号，统计侧只把它转换为 HMAC 哈希落库，不保存明文用户编号。</p>
 *
 * @param eventId    稳定事件键，固定格式 {@code favorite:{outbox自增id}}
 * @param userId     用户服务内部用户编号，仅用于计算去重哈希
 * @param targetType PRODUCT 菜品或 WINDOW 店铺；WINDOW 事件不进入菜品收藏榜
 * @param targetId   菜品或窗口编号
 * @param active     本次动作：true 收藏、false 取消（取消墓碑）
 * @param changedAt  用户库记录的变更时间，按 UTC+8 解释，用于归属自然月/自然周
 */
public record FavoriteStatisticsMessage(String eventId, Long userId, String targetType, Long targetId,
                                        Boolean active, LocalDateTime changedAt) {

    /**
     * 事件键格式：前缀固定 favorite:，后接不带前导零的正整数发件箱编号。
     */
    private static final Pattern EVENT_ID_PATTERN = Pattern.compile("favorite:([1-9][0-9]{0,18})");

    /**
     * 校验事件字段完整性与格式；非法消息直接拒绝并交 Broker 重试/死信，不猜测修复。
     *
     * @return true 表示字段完整、事件键格式合法且目标类型受支持
     */
    public boolean valid() {
        if (eventId == null || !EVENT_ID_PATTERN.matcher(eventId).matches()) {
            return false;
        }
        if (userId == null || userId <= 0 || targetId == null || targetId <= 0) {
            return false;
        }
        if (!("PRODUCT".equals(targetType) || "WINDOW".equals(targetType))) {
            return false;
        }
        return active != null && changedAt != null;
    }

    /**
     * 从事件键中解析数值版本（发件箱自增编号）；必须在 {@link #valid()} 通过后调用。
     *
     * @return 数值版本，同一关系按该值严格比较新旧
     * @throws IllegalArgumentException 事件键非法或数值超出 long 范围
     */
    public long sourceVersion() {
        Matcher matcher = EVENT_ID_PATTERN.matcher(eventId == null ? "" : eventId);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("收藏事件编号无效");
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("收藏事件版本超出范围", exception);
        }
    }
}
