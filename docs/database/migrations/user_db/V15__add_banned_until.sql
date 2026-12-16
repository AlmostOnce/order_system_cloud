-- 封禁截止时间：处罚升级制与人工封禁的量刑字段（违规处置方案 §2.1）。
-- 语义约定：status=0 且 banned_until IS NULL 表示永久封禁；status=1 时该列必须为空
-- （解封由服务端条件更新清掉历史值，防止残留的过去时间被登录惰性解封误判）。
-- 可重复执行性：ADD COLUMN 不带 IF NOT EXISTS（MySQL 8.0 已支持，但为兼容旧客户端
-- 保留显式报错），重复执行会因列已存在而失败——执行前先用 SHOW COLUMNS 核验。
SET NAMES utf8mb4;

USE user_db;

ALTER TABLE users
    ADD COLUMN banned_until DATETIME NULL COMMENT '封禁截止时间：仅 status=0 时有意义；NULL 表示永久封禁';

-- 惰性解封（登录/令牌刷新时判断到期）与封禁展示都要按该列过滤，补索引避免全表扫描。
ALTER TABLE users
    ADD INDEX idx_users_banned_until (banned_until);
