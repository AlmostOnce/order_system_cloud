package com.hbue.ordering.file.vo;

import java.time.LocalDateTime;

/**
 * 管理端图片黑名单记录视图。
 *
 * <p>用于让管理员「看见自己拉黑了什么」：对象键是技术主键，无法凭摘要认出图片，
 * 因此这里一并返回来源文件键、业务位、上传者、原始文件名、MIME 与大小等封禁时的
 * 证据快照。上传者与操作者的展示名由管理端另按账号目录批量解析，文件服务不跨库
 * 读取用户表，也不在响应里返回密码、邮箱等账号敏感字段。</p>
 *
 * <p>{@code previewAvailable} 表示物理文件是否仍在。旧版封禁逻辑在零引用时会回收
 * 物理文件，迁移前的历史记录可能已无法预览；该字段让前端如实显示「不可预览」，
 * 而不是给一个必然失败的点击入口。</p>
 *
 * @param id              黑名单记录主键
 * @param objectKey       内容对象键（SHA-256 派生），撤销与排障使用
 * @param sourceFileKey   触发封禁的来源文件键；解封时恢复该引用
 * @param bizType         业务类型快照，如 USER_AVATAR/WINDOW_IMAGE/COMMENT_IMAGE
 * @param bizRef          关联业务主键快照，可为空
 * @param uploaderId      上传者用户 ID；历史记录可能为空
 * @param originalName    原始文件名快照
 * @param contentType     MIME 类型快照
 * @param fileSize        内容字节数快照
 * @param reason          封禁原因
 * @param operatorId      执行封禁的操作者用户 ID
 * @param source          MODERATION 违规处置 / ADMIN_MANUAL 管理端手动拉黑
 * @param status          1 生效，0 已解封
 * @param revokedBy       执行解封的管理员用户 ID；未解封时为 null
 * @param revokedAt       解封时间；未解封时为 null
 * @param createdAt       封禁时间
 * @param previewAvailable 物理文件是否仍在，false 表示只能看证据字段、不能预览
 * @author order-system
 * @date 2026-12-01
 */
public record FileBlacklistItemVO(
        Long id,
        String objectKey,
        String sourceFileKey,
        String bizType,
        Long bizRef,
        Long uploaderId,
        String originalName,
        String contentType,
        Long fileSize,
        String reason,
        Long operatorId,
        String source,
        Integer status,
        Long revokedBy,
        LocalDateTime revokedAt,
        LocalDateTime createdAt,
        boolean previewAvailable
) {
}
