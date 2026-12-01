package com.hbue.ordering.file.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文件内容黑名单持久化对象。
 *
 * <p>映射 file_db 中的 file_blacklist 表，按对象键（内容 SHA-256 摘要）封禁违规内容。
 * 为什么封对象键而不是文件键：每次上传都会生成新的随机 fileKey，但物理文件按内容摘要
 * 去重——封某个 fileKey 挡不住「同一张图重新上传一次拿到新键」的绕过；封对象键意味着
 * 封的是这份内容本身，无论换多少个文件键、传到哪个业务类型位都进不来。</p>
 *
 * <p>连带语义（已在处置方案中确认接受）：如果其他用户曾上传过相同内容，也会被一并封禁。
 * 违规内容按"这份内容不允许再进入平台"处置，不做按上传者区分。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Data
@TableName("file_blacklist")
public class FileBlacklistDO {

    /**
     * 黑名单记录主键。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 被封禁内容的对象键（SHA-256 摘要派生的存储路径），唯一。
     */
    @TableField("object_key")
    private String objectKey;

    /**
     * 封禁原因，供审计与排障使用。
     */
    @TableField("reason")
    private String reason;

    /**
     * 执行封禁的管理员用户 ID；经由内部调用时为发起处置的服务方操作者。
     */
    @TableField("operator_id")
    private Long operatorId;

    /**
     * 封禁时间。
     */
    @TableField("created_at")
    private LocalDateTime createdAt;
}
