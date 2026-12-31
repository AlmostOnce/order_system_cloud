package com.hbue.ordering.statistics.service.impl;

import com.hbue.ordering.statistics.mapper.FavoriteRankingMapper;
import com.hbue.ordering.statistics.messaging.FavoriteStatisticsMessage;
import com.hbue.ordering.statistics.model.FavoriteEventDO;
import com.hbue.ordering.statistics.model.FavoriteStateDO;
import com.hbue.ordering.statistics.service.FavoriteProjectionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 收藏事件投影写入实现：收藏事件事实表与当前状态表唯一的写入口。
 *
 * <p>幂等与并发规则：
 * <ul>
 *   <li>事实表用 {@code INSERT IGNORE} 借主键/版本唯一键原子判重，冲突后回查比对载荷，
 *       一致则吸收、不一致则抛异常回滚交 MQ 重试，绝不静默覆盖；</li>
 *   <li>状态表用单条版本条件 upsert，版本比较在数据库行锁内完成，实时消费与历史回填并发安全；</li>
 *   <li>同一事务内先写事实再写状态，任何 SQL 异常都向外抛出触发 Broker 重投。</li>
 * </ul>
 * 隐私边界：只保存 HMAC-SHA256 哈希，任何表都不落明文用户编号。</p>
 */
@Service
public class FavoriteProjectionServiceImpl implements FavoriteProjectionService {

    /**
     * HMAC 算法名称，输出 32 字节并转为 64 位小写十六进制。
     */
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    /**
     * 收藏榜事实表与状态表数据访问层。
     */
    private final FavoriteRankingMapper mapper;

    /**
     * 用户哈希密钥，由配置注入；上线后不得随意轮换，否则同一用户会被重新计数。
     */
    private final String hashSecret;

    /**
     * 注入 Mapper 与哈希密钥；密钥缺失时启动失败，避免以空密钥生成可被碰撞的哈希。
     *
     * @param mapper     收藏榜数据访问层
     * @param hashSecret HMAC 密钥（来自 statistics.favorite.hash-secret）
     */
    public FavoriteProjectionServiceImpl(FavoriteRankingMapper mapper,
                                         @Value("${statistics.favorite.hash-secret:}") String hashSecret) {
        if (hashSecret == null || hashSecret.isBlank()) {
            throw new IllegalStateException("收藏榜用户哈希密钥未配置");
        }
        this.mapper = mapper;
        this.hashSecret = hashSecret;
    }

    /**
     * 投影一条收藏变更事件：同一事务写事实表与状态表。
     *
     * <p>窗口收藏不进入菜品收藏榜，直接返回；事实表冲突时回查逐字段比对，
     * 不同载荷视为异常并抛错回滚，让消息进入重试/死信排查。</p>
     *
     * @param event 已校验的收藏事件
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyEvent(FavoriteStatisticsMessage event) {
        if (event == null || !event.valid()) {
            throw new IllegalArgumentException("收藏榜单事件格式无效");
        }
        if (!"PRODUCT".equals(event.targetType())) {
            // 仅统计菜品收藏；窗口收藏不落任何统计表。
            return;
        }
        long sourceVersion = event.sourceVersion();
        String userHash = hashUser(event.userId(), hashSecret);
        LocalDateTime changedAt = normalizeToMillis(event.changedAt());

        FavoriteEventDO fact = new FavoriteEventDO();
        fact.setEventId(event.eventId());
        fact.setSourceVersion(sourceVersion);
        fact.setProductId(event.targetId());
        fact.setUserHash(userHash);
        fact.setActive(event.active());
        fact.setChangedAt(changedAt);

        if (mapper.insertEventIfAbsent(fact) == 0) {
            // 主键或版本唯一键冲突：回查既有事实并逐字段比对，防止不同载荷被静默吞掉。
            FavoriteEventDO stored = mapper.selectEventByEventId(event.eventId());
            if (stored == null) {
                FavoriteEventDO byVersion = mapper.selectEventBySourceVersion(sourceVersion);
                if (byVersion != null) {
                    throw new IllegalStateException("收藏事件版本与既有事件冲突");
                }
                throw new IllegalStateException("收藏事件已存在但无法读取，拒绝确认消息");
            }
            boolean same = Objects.equals(stored.getSourceVersion(), sourceVersion)
                    && Objects.equals(stored.getProductId(), event.targetId())
                    && Objects.equals(stored.getUserHash(), userHash)
                    && Objects.equals(stored.getActive(), event.active())
                    && stored.getChangedAt() != null
                    && normalizeToMillis(stored.getChangedAt()).equals(changedAt);
            if (!same) {
                throw new IllegalStateException("同一收藏事件对应了不同的事实载荷");
            }
        }

        // 状态表按版本号严格递增更新；取消墓碑保留，旧事件迟到也不会复活。
        upsertState(event.targetId(), userHash, sourceVersion, event.active(), changedAt);
    }

    /**
     * 投影一条当前有效收藏关系快照：只写状态表，不写事实表。
     *
     * <p>老收藏没有真实发件箱事件（sourceVersion=0），只贡献总榜净收藏人数；
     * 版本条件 upsert 保证不会覆盖已有更新版本的状态或取消墓碑。</p>
     *
     * @param userId        用户内部编号
     * @param targetType    PRODUCT 或 WINDOW
     * @param targetId      菜品或窗口编号
     * @param sourceVersion 该关系最新可见发件箱编号，无事件时为 0
     * @param active        必须为 true（快照只导出当前有效关系）
     * @param changedAt     关系创建时间
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applySnapshot(Long userId, String targetType, Long targetId, Long sourceVersion,
                              Boolean active, LocalDateTime changedAt) {
        if (userId == null || userId <= 0 || targetId == null || targetId <= 0
                || sourceVersion == null || sourceVersion < 0 || !Boolean.TRUE.equals(active)
                || changedAt == null
                || !("PRODUCT".equals(targetType) || "WINDOW".equals(targetType))) {
            throw new IllegalArgumentException("收藏历史快照格式无效");
        }
        if (!"PRODUCT".equals(targetType)) {
            // 快照中的窗口收藏不进入菜品收藏榜。
            return;
        }
        String userHash = hashUser(userId, hashSecret);
        upsertState(targetId, userHash, sourceVersion, true, normalizeToMillis(changedAt));
    }

    /**
     * 版本保护写入状态行；调用方必须处于事务中，保证与事实写入原子提交。
     *
     * @param productId     菜品编号
     * @param userHash      用户去重哈希
     * @param sourceVersion 数值版本
     * @param active        当前状态
     * @param changedAt     状态变更时间（毫秒精度）
     */
    private void upsertState(Long productId, String userHash, long sourceVersion,
                             boolean active, LocalDateTime changedAt) {
        FavoriteStateDO state = new FavoriteStateDO();
        state.setProductId(productId);
        state.setUserHash(userHash);
        state.setSourceVersion(sourceVersion);
        state.setActive(active);
        state.setChangedAt(changedAt);
        // 幂等重放或旧版本可能使 MySQL 返回 0 行变化，只有 SQL 异常才算写入失败。
        mapper.upsertStateIfNewer(state);
    }

    /**
     * 计算用户去重哈希：HMAC-SHA256(userId 十进制字符串, secret) 的 64 位小写十六进制。
     *
     * <p>确定性输出使同一用户在同一菜品上只占一行；密钥由配置注入且不在任何接口返回。</p>
     *
     * @param userId 用户内部编号
     * @param secret HMAC 密钥
     * @return 64 位小写十六进制哈希
     */
    public static String hashUser(long userId, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            byte[] digest = mac.doFinal(Long.toString(userId).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("收藏榜用户哈希计算失败", exception);
        }
    }

    /**
     * 统一时间精度到毫秒，与 DATETIME(3) 落库精度一致，避免重复消息比对因纳秒尾差误判冲突。
     *
     * @param time 原始时间
     * @return 截断到毫秒的时间
     */
    private static LocalDateTime normalizeToMillis(LocalDateTime time) {
        return time.truncatedTo(ChronoUnit.MILLIS);
    }
}
