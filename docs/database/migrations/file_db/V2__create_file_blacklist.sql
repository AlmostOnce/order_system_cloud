-- 违规头像处置（台账 B4）：按内容封禁的上传黑名单。
-- 设计要点：封「对象键（内容 SHA-256）」而不是「文件键」——每次上传都会生成新的随机
-- fileKey，按 fileKey 封禁挡不住同一内容重新上传；按 object_key 封禁封的是内容本身，
-- 同一张图无论换多少个文件键、传到哪个业务位都无法入库。连带语义（已确认接受）：
-- 其他用户上传过的相同内容也会被一并封禁，违规内容按「这份内容不允许进入平台」处置。
-- UTF-8 编码；第一条可执行语句必须声明客户端字符集，防止中文注释落库双重编码。
SET NAMES utf8mb4;

-- 迁移脚本可独立执行：命令未显式指定库时，先切到 file_db。
USE `file_db`;

CREATE TABLE IF NOT EXISTS `file_blacklist` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '黑名单记录主键',
    `object_key` VARCHAR(128) NOT NULL COMMENT '被封禁内容的对象键（SHA-256 摘要派生），唯一',
    `reason` VARCHAR(255) NOT NULL DEFAULT '' COMMENT '封禁原因，供审计与排障使用',
    `operator_id` BIGINT NULL COMMENT '执行封禁的管理员用户 ID',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '封禁时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_file_blacklist_object_key` (`object_key`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '文件内容黑名单：按对象键封禁，阻止同一内容再次上传';
