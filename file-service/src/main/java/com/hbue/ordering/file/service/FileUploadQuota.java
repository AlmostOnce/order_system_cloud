package com.hbue.ordering.file.service;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 按「用户 + 自然日」限制图片上传次数与字节数。
 *
 * <p>为什么必须限：上传接口原本只要登录就能传 5MB 图片，没有次数与总量上限。
 * 一个脚本账号可把磁盘灌满，磁盘写满会让头像、菜品图、评价图一起返回 500；
 * 文件读取接口又是匿名的，等于把学校域名变成免费图床。</p>
 *
 * <p>计数放在共享 Redis，多实例部署时额度仍然共享。两个 Key 的 TTL 只在首次创建时设置，
 * 到业务时区（东八区）次日零点自动过期，因此不需要清理任务，也不会因为持续上传而续期。</p>
 *
 * <p>失败行为：Redis 未明确返回计数时按不可用量处理，拒绝写入；
 * 超限请求在落盘之前就抛出，不产生任何磁盘写入与文件元数据。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Component
public class FileUploadQuota {

    /**
     * 业务时区：日期分界必须按东八区自然日，不能用服务器默认时区。
     */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * Redis 计数器前缀。
     */
    private static final String KEY_PREFIX = "file:upload:quota:";

    /**
     * Redis 操作组件。
     */
    private final RedisOperationsService redis;

    /**
     * 每用户每日允许上传的文件数。
     */
    private final int maxFilesPerDay;

    /**
     * 每用户每日允许上传的字节数。
     */
    private final long maxBytesPerDay;

    /**
     * 创建上传配额组件。
     *
     * @param redis           Redis 操作组件
     * @param maxFilesPerDay  每用户每日次数上限
     * @param maxBytesPerDay  每用户每日字节数上限
     */
    public FileUploadQuota(
            RedisOperationsService redis,
            @Value("${file.upload-quota.max-files-per-day:100}") int maxFilesPerDay,
            @Value("${file.upload-quota.max-bytes-per-day:52428800}") long maxBytesPerDay
    ) {
        this.redis = redis;
        // 非正数配置等于关闭限制，会让脚本账号无上限上传，启动时直接纠正为 1。
        this.maxFilesPerDay = Math.max(1, maxFilesPerDay);
        this.maxBytesPerDay = Math.max(1L, maxBytesPerDay);
    }

    /**
     * 占用一次上传配额；超出次数或字节数时拒绝，调用方必须在实际写盘之前调用。
     *
     * <p>注意：计数在写盘之前扣除，被拒绝的请求也已经计入次数。这是有意为之——
     * 被配额拒绝的请求同样是请求成本，不能让攻击者用超限请求无限消耗 Redis 写操作。</p>
     *
     * @param uploaderId 当前登录用户 ID，来自已验签 JWT
     * @param bytes      本次上传的字节数，取 MultipartFile 上报的大小
     * @throws BusinessException 配额状态未知或已超限时抛出
     */
    public void reserve(Long uploaderId, long bytes) {
        if (uploaderId == null || uploaderId <= 0) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "登录状态无效，请重新登录");
        }
        String day = LocalDate.now(BUSINESS_ZONE).toString();
        String prefix = KEY_PREFIX + day + ":" + uploaderId + ':';
        // 自然日窗口：到下一个东八区零点的剩余时长，跨天自动换 Key。
        Duration ttl = Duration.between(
                ZonedDateTime.now(BUSINESS_ZONE),
                ZonedDateTime.now(BUSINESS_ZONE).truncatedTo(ChronoUnit.DAYS).plusDays(1)
        );

        Long files = redis.increment(prefix + "files", ttl);
        Long total = redis.increment(prefix + "bytes", ttl);
        // Redis 无法确认计数时拒绝：放行等于配额失效，而磁盘写满会影响全站图片。
        if (files == null || total == null) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "上传配额暂不可用，请稍后重试");
        }
        if (files > maxFilesPerDay || total > maxBytesPerDay) {
            throw new BusinessException(CommonErrorCode.TOO_MANY_REQUESTS, "今日上传次数或流量已超过限制");
        }
    }
}
