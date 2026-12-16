-- 会话失效原因标记：客户端在被踢下线时展示准确的 toast 文案；执行前核对目标库与版本。
-- 背景：credential_version 递增有多种原因（强制下线、改密码、邮箱验证、注销申请、改角色），
-- 客户端只能看到「登录失效」，无法区分是不是被管理员踢的。本列只由强制下线写入，
-- 其余递增版本的操作全部清空，使它始终表示「最近一次版本变更是否为强制下线」。
SET NAMES utf8mb4;

USE user_db;

ALTER TABLE users
    ADD COLUMN sessions_revoked_at DATETIME NULL
    COMMENT '最近一次被管理员强制下线的时间；其它凭据版本变更（改密/邮箱验证/注销/改角色）一律清空' AFTER banned_until;
