package com.hbue.ordering.file.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 图片内容黑名单持久化对象。
 *
 * <p>映射 file_db 中的 file_blacklist 表，按对象键（内容 SHA-256 摘要）封禁违规图片。
 * 为什么封对象键而不是文件键：每次上传都会生成新的随机 fileKey，但物理文件按内容摘要
 * 去重——封某个 fileKey 挡不住「同一张图重新上传一次拿到新键」的绕过；封对象键意味着
 * 封的是这份内容本身，无论换多少个文件键、传到哪个业务类型位都进不来。</p>
 *
 * <p>本表同时承担「给人看的证据」职责：除 object_key 外，封禁当下还要快照来源文件键、
 * 业务位、上传者、原文件名、MIME 与大小。管理员不可能凭摘要认出图片，管理端列表必须
 * 依赖这些字段与预览接口；没有证据就无法处理误封。物理文件在封禁后保留，公开文件键
 * 逻辑删除，内容读取接口按本表状态返回 403，因此现有页面上的同内容图片也会同步停止加载。</p>
 *
 * <p>连带语义（已确认接受）：如果其他用户曾上传过相同内容，也会被一并封禁。
 * 违规内容按「这份内容不允许再进入平台」处置，不做按上传者区分。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Data
@TableName("file_blacklist")
public class FileBlacklistDO {

    /**
     * 状态：封禁生效。
     */
    public static final int STATUS_ACTIVE = 1;

    /**
     * 状态：已解封。
     */
    public static final int STATUS_REVOKED = 0;

    /**
     * 来源：违规处置（头像重置等内部处置自动发起）。
     */
    public static final String SOURCE_MODERATION = "MODERATION";

    /**
     * 来源：管理端手动拉黑。
     */
    public static final String SOURCE_ADMIN_MANUAL = "ADMIN_MANUAL";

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
     * 触发封禁的对外文件键；解封时只恢复这一条引用，其他同内容引用从未被删除。
     */
    @TableField("source_file_key")
    private String sourceFileKey;

    /**
     * 被封图片的业务类型快照，用于管理端辨认图片来源位置。
     */
    @TableField("biz_type")
    private String bizType;

    /**
     * 被封图片关联的业务主键快照，可为空。
     */
    @TableField("biz_ref")
    private Long bizRef;

    /**
     * 上传者用户 ID 快照；展示名由管理端按账号目录解析，避免文件库跨库读用户表。
     */
    @TableField("uploader_id")
    private Long uploaderId;

    /**
     * 原始文件名快照，仅供管理端辨认，不参与存储路径。
     */
    @TableField("original_name")
    private String originalName;

    /**
     * MIME 类型快照，预览接口据此设置响应头。
     */
    @TableField("content_type")
    private String contentType;

    /**
     * 内容字节数快照，用于预览接口的 Content-Length。
     */
    @TableField("file_size")
    private Long fileSize;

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
     * 封禁来源：MODERATION 违规处置，ADMIN_MANUAL 管理端手动拉黑。
     */
    @TableField("source")
    private String source;

    /**
     * 状态：1 生效，0 已解封。上传拦截与内容读取只认 1。
     */
    @TableField("status")
    private Integer status;

    /**
     * 执行解封的管理员用户 ID。
     */
    @TableField("revoked_by")
    private Long revokedBy;

    /**
     * 解封时间。
     */
    @TableField("revoked_at")
    private LocalDateTime revokedAt;

    /**
     * 封禁时间；解封后保留，供追溯。
     */
    @TableField("created_at")
    private LocalDateTime createdAt;
}
