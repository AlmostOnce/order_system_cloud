-- 图片黑名单管理端化：在原有「按内容对象键拦截」之上补齐可读证据与解封状态。
-- 背景：原表只有 object_key（SHA-256 派生），管理员无法凭一串摘要认出被拉黑的图片，
-- 且封禁时零引用会回收物理文件，误封后无法找回。本次迁移增加来源文件键、业务位、
-- 上传者、原文件名、内容类型与大小等快照，并保留 status / revoked_* 支持解封与追溯。
-- 注意：物理文件是否保留由文件服务业务逻辑决定（封禁后不再回收），本表只存证据索引。
-- UTF-8 编码；第一条可执行语句必须声明客户端字符集，防止中文注释落库双重编码。
SET NAMES utf8mb4;

-- 迁移脚本可独立执行：命令未显式指定库时，先切到 file_db。
USE `file_db`;

ALTER TABLE `file_blacklist`
    ADD COLUMN `source_file_key` VARCHAR(64) NULL COMMENT '触发本次封禁的对外文件键，供解封时恢复引用' AFTER `object_key`,
    ADD COLUMN `biz_type` VARCHAR(32) NULL COMMENT '被封图片的业务类型快照，如 USER_AVATAR/WINDOW_IMAGE/COMMENT_IMAGE' AFTER `source_file_key`,
    ADD COLUMN `biz_ref` BIGINT NULL COMMENT '被封图片关联的业务主键快照，可为空' AFTER `biz_type`,
    ADD COLUMN `uploader_id` BIGINT NULL COMMENT '上传者用户 ID 快照；展示名由管理端按账号目录解析' AFTER `biz_ref`,
    ADD COLUMN `original_name` VARCHAR(255) NULL COMMENT '原始文件名快照，仅供管理端辨认' AFTER `uploader_id`,
    ADD COLUMN `content_type` VARCHAR(100) NULL COMMENT 'MIME 类型快照，预览接口据此设置响应头' AFTER `original_name`,
    ADD COLUMN `file_size` BIGINT NULL COMMENT '内容字节数快照' AFTER `content_type`,
    ADD COLUMN `source` VARCHAR(32) NOT NULL DEFAULT 'MODERATION' COMMENT '封禁来源：MODERATION 违规处置自动发起，ADMIN_MANUAL 管理端手动拉黑' AFTER `operator_id`,
    ADD COLUMN `status` TINYINT NOT NULL DEFAULT 1 COMMENT '状态：1 生效，0 已解封；上传拦截与页面加载只认 1' AFTER `source`,
    ADD COLUMN `revoked_by` BIGINT NULL COMMENT '执行解封的管理员用户 ID' AFTER `status`,
    ADD COLUMN `revoked_at` DATETIME NULL COMMENT '解封时间' AFTER `revoked_by`,
    ADD KEY `idx_file_blacklist_status_id` (`status`, `id`);

-- 存量记录来自违规头像处置，按对象键回填最近一条文件元数据作为证据快照。
-- 这些记录的物理文件在旧逻辑下可能已被回收，预览会返回 404，但元数据仍可用于辨认。
UPDATE `file_blacklist` b
LEFT JOIN `file_objects` f
    ON f.`file_id` = (
        SELECT MAX(f2.`file_id`) FROM `file_objects` f2 WHERE f2.`object_key` = b.`object_key`
    )
SET b.`source_file_key` = COALESCE(b.`source_file_key`, f.`file_key`),
    b.`biz_type` = COALESCE(b.`biz_type`, f.`biz_type`),
    b.`biz_ref` = COALESCE(b.`biz_ref`, f.`biz_ref`),
    b.`uploader_id` = COALESCE(b.`uploader_id`, f.`uploader_id`),
    b.`original_name` = COALESCE(b.`original_name`, f.`original_name`),
    b.`content_type` = COALESCE(b.`content_type`, f.`content_type`),
    b.`file_size` = COALESCE(b.`file_size`, f.`file_size`)
WHERE f.`file_id` IS NOT NULL;
