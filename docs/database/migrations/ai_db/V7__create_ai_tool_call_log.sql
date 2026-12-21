-- AI 工具调用审计表：记录模型调用只读业务工具的事实，供安全排查、耗时分析与越权追溯。
--
-- 用途：一轮对话中模型可能多次调用只读工具，每次执行都追加一行，记录工具名、
-- 入参摘要、耗时与结果状态。不记录下游完整响应体，也不记录模型生成的原始参数全文，
-- 避免把业务数据或用户输入副本落到审计表。
--
-- 失败不阻断对话：审计写入异常只记日志，工具本身的返回结果不受影响。
--
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
SET NAMES utf8mb4;

USE ai_db;

CREATE TABLE IF NOT EXISTS ai_tool_call_log
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    user_id     BIGINT          NOT NULL COMMENT '调用者内部用户编号，来自已验证 JWT',
    scene_code  VARCHAR(32)     NOT NULL DEFAULT '' COMMENT 'AI 场景编码',
    tool_name   VARCHAR(64)     NOT NULL COMMENT '工具名，例如 searchMenu',
    args_digest VARCHAR(200)    NOT NULL DEFAULT '' COMMENT '参数摘要（截断后的工具名与关键入参），不含下游响应',
    duration_ms INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '工具执行耗时（毫秒）',
    status      VARCHAR(16)     NOT NULL COMMENT '结果状态：SUCCESS / FAILED',
    error_code  VARCHAR(32)     NOT NULL DEFAULT '' COMMENT '失败时的错误码，成功为空',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    PRIMARY KEY (id),
    -- 按用户与时间查询调用轨迹，支撑越权排查与用量分析。
    KEY idx_ai_tool_call_log_user (user_id, created_at),
    -- 按工具名统计失败率与耗时。
    KEY idx_ai_tool_call_log_tool (tool_name, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 只读工具调用审计表';
