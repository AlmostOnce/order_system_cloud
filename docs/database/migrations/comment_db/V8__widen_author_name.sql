-- 违规昵称处置（NICKNAME_MODERATION_PLAN §4）：三张快照表 author_name 64 -> 128，
-- 容纳 v3 的 81 字处置名快照；只扩列宽，历史行不动（旧短值落在 128 列里合法）。
-- v4 新处置名固定 21 字，扩列保留用于兼容 v3 存量长名，不回滚。
-- 注意：先执行本迁移再发布新代码，顺序不能反（旧列宽写 81 字会 Data too long）。
SET NAMES utf8mb4;
USE comment_db;

ALTER TABLE comments
    MODIFY COLUMN author_name VARCHAR(128) NOT NULL COMMENT '评价时的用户昵称快照';
ALTER TABLE window_reviews
    MODIFY COLUMN author_name VARCHAR(128) NOT NULL COMMENT '评价时的用户昵称';
ALTER TABLE review_discussion
    MODIFY COLUMN author_name VARCHAR(128) NOT NULL COMMENT '评论时的展示名快照：学生昵称或商家档口名';
