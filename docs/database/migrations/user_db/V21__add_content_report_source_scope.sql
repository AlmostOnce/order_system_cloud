-- 举报来源归属（G3，2026-12-30）：评论类举报固化来源档口与餐厅，供食堂经理数据范围过滤与举报处置鉴权。
-- 只给 COMMENT 类型的举报写入来源；AVATAR/NICKNAME 以及反查失败的历史记录保持 NULL，仅系统管理员与总经理可见。
-- 全部语句按 information_schema 判断后执行，重复执行不报错；执行前已备份 content_report。
SET NAMES utf8mb4;
USE user_db;

-- 来源讨论所属档口编号：用于识别举报内容归属，不存内部用户主键。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE() AND table_name = 'content_report' AND column_name = 'source_window_id'),
              'SELECT 1',
              'ALTER TABLE content_report ADD COLUMN source_window_id BIGINT UNSIGNED NULL COMMENT ''举报来源讨论所属档口 ID；非评论类或反查失败为 NULL'' AFTER target_user_name');
PREPARE content_report_ddl FROM @ddl;
EXECUTE content_report_ddl;
DEALLOCATE PREPARE content_report_ddl;

-- 修正早期脚本把关键字 COMMENT 误写进注释文本的问题：已存在且注释以 COMMENT 开头时按完整列定义重写注释。
-- MODIFY COLUMN 必须完整保留 BIGINT UNSIGNED NULL DEFAULT NULL，漏写会改变列的可空性或类型。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE() AND table_name = 'content_report'
                       AND column_name = 'source_window_id' AND column_comment LIKE 'COMMENT %'),
              'ALTER TABLE content_report MODIFY COLUMN source_window_id BIGINT UNSIGNED NULL DEFAULT NULL COMMENT ''举报来源讨论所属档口 ID；非评论类或反查失败为 NULL''',
              'SELECT 1');
PREPARE content_report_ddl FROM @ddl;
EXECUTE content_report_ddl;
DEALLOCATE PREPARE content_report_ddl;

-- 来源档口所属餐厅编号：食堂经理只能查看并处置本餐厅来源的 COMMENT 类举报；历史 NULL 不向食堂经理开放。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE() AND table_name = 'content_report' AND column_name = 'source_restaurant_id'),
              'SELECT 1',
              'ALTER TABLE content_report ADD COLUMN source_restaurant_id BIGINT UNSIGNED NULL COMMENT ''举报来源档口所属餐厅 ID；用于食堂经理范围过滤，历史数据为 NULL'' AFTER source_window_id');
PREPARE content_report_ddl FROM @ddl;
EXECUTE content_report_ddl;
DEALLOCATE PREPARE content_report_ddl;

-- 同上：修正餐厅来源列注释前缀；保留 BIGINT UNSIGNED NULL DEFAULT NULL 完整定义。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE() AND table_name = 'content_report'
                       AND column_name = 'source_restaurant_id' AND column_comment LIKE 'COMMENT %'),
              'ALTER TABLE content_report MODIFY COLUMN source_restaurant_id BIGINT UNSIGNED NULL DEFAULT NULL COMMENT ''举报来源档口所属餐厅 ID；用于食堂经理范围过滤，历史数据为 NULL''',
              'SELECT 1');
PREPARE content_report_ddl FROM @ddl;
EXECUTE content_report_ddl;
DEALLOCATE PREPARE content_report_ddl;

-- 举报列表与状态处置按来源餐厅、对象类型和状态过滤，补组合索引避免聚合前全表扫描。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics
                     WHERE table_schema = DATABASE() AND table_name = 'content_report' AND index_name = 'idx_content_report_source_restaurant'),
              'SELECT 1',
              'ALTER TABLE content_report ADD INDEX idx_content_report_source_restaurant (source_restaurant_id, target_type, status)');
PREPARE content_report_ddl FROM @ddl;
EXECUTE content_report_ddl;
DEALLOCATE PREPARE content_report_ddl;
