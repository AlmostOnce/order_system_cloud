SET NAMES utf8mb4;

-- 超时未支付订单的兜底扫描索引。
--
-- 背景：超时关单原先只有 RocketMQ 延迟消息一条链路，消息进入死信后订单会永久停留在待支付。
-- 新增的数据库兜底任务按「status = '待支付' AND expires_at < CURRENT_TIMESTAMP」扫描，
-- 没有索引时会退化为全表扫描，订单量上来后会与下单、列表查询争抢 IO。
--
-- 索引列顺序说明：status 是等值条件且选择性强，放在最左；expires_at 承担范围过滤与排序，
-- 两者组合即可覆盖扫描的 WHERE 与 ORDER BY，不需要额外回表排序。
--
-- 执行前：备份 orders，并 SHOW INDEX FROM orders 确认没有等价的 (status, expires_at) 组合索引。
-- 执行后：用 EXPLAIN 核对扫描 SQL 走 idx_order_status_expires，且不出现 Using filesort。
-- 只新增索引，不修改任何订单、金额、状态或库存数据。
ALTER TABLE orders
    ADD INDEX idx_order_status_expires (status, expires_at) COMMENT '超时未支付订单兜底扫描';

-- 本脚本只能执行一次；若已存在等价索引，应跳过本语句，禁止重复创建。
-- 回退需确认兜底扫描任务已关闭后人工 DROP 上述索引，不删除业务数据；不提供自动破坏性回退。
