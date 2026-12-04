-- 举报定位（第二类功能断链）：把举报落到具体账号，支持从队列直接跳到账号页处置。
-- 新增两列都允许为空/默认空：老客户端未回传来源评论标识时，举报照常受理，只是无法一键处置。
SET NAMES utf8mb4;
USE user_db;

ALTER TABLE content_report
    ADD COLUMN target_user_uuid VARCHAR(36) NULL COMMENT '被举报内容作者的对外标识；反查失败时为 NULL' AFTER target_content,
    ADD COLUMN target_user_name VARCHAR(128) NOT NULL DEFAULT '' COMMENT '被举报内容作者的昵称快照，仅用于列表辨认，不作为处置依据' AFTER target_user_uuid,
    ADD KEY idx_content_report_target_user (target_user_uuid);
