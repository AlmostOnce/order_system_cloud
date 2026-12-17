-- AI 服务基础库：场景开关、Prompt 版本、模型调用审计与反馈表。
--
-- 独立成库 ai_db：AI 服务只持有自己的场景/Prompt/审计数据；订单、商品、库存等
-- 业务事实仍归各自服务所有，AI 不跨库直连、不建立跨库外键。向量索引（无论最终
-- 选择 ES 还是其它向量库）暂不在本脚本定义，留待选型决策后另起迁移。
--
-- 本脚本幂等，可重复执行：建库、建账号、建表均带 IF NOT EXISTS；种子数据依赖
-- 唯一键与 INSERT IGNORE，不会覆盖已存在的配置或已改过的 Prompt。
--
-- SET NAMES 必须是第一条可执行语句。客户端默认连接字符集不是 utf8mb4 时，MySQL
-- 会把本文件的中文注释按 latin1 解释一次再转存为 utf8mb4，落库即成为双重编码乱码，
-- 事后只能逐列 ALTER 重写。执行时同时使用 --default-character-set=utf8mb4。
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS ai_db
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

-- 开发环境最小服务账号：只授予 ai_db 的 DML 权限，DDL 仍由迁移管理员执行。
-- 这与其它业务服务的建号方式一致；生产环境必须覆盖开发密码。
-- 注意 CREATE USER IF NOT EXISTS 不会更新已存在账号的密码；如轮换密码需另行
-- ALTER USER 'ai_service'@'%' IDENTIFIED BY '<新密码>'。
CREATE USER IF NOT EXISTS 'ai_service'@'%' IDENTIFIED BY 'ai_password_dev_2026';
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_db.* TO 'ai_service'@'%';
FLUSH PRIVILEGES;

USE ai_db;

-- AI 场景配置：P0-1 只使用 enabled 开关。关闭场景后接口直接返回降级错误，
-- 不查询 Prompt、不调用模型，因此也无需回滚 Prompt 或模型配置。
CREATE TABLE IF NOT EXISTS ai_scene_config
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    scene_code  VARCHAR(64)     NOT NULL COMMENT '场景编码，与 AiScene 及 Prompt 的 code 一致',
    enabled     TINYINT         NOT NULL DEFAULT 1 COMMENT '场景开关：1 启用，0 关闭',
    description VARCHAR(255)    NULL COMMENT '场景用途说明，便于运营识别',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    -- 一个场景只能有一行配置，服务按 scene_code 等值查询。
    UNIQUE KEY uk_ai_scene_code (scene_code)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 场景开关配置';

-- Prompt 模板：同一 code 可保存多个不可变版本，调用时读 status=ACTIVE 中 version 最大者。
-- 没有数据库层的“每 code 仅一个 ACTIVE”约束（MySQL 无部分唯一索引），发布新版本时
-- 应先把旧 ACTIVE 置 ARCHIVED，再插入新 ACTIVE；即使并存，查询也按版本倒序确定选择。
-- 表上唯一键 (code, version) 防止同一版本重复。
CREATE TABLE IF NOT EXISTS ai_prompt_template
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    code        VARCHAR(64)     NOT NULL COMMENT 'Prompt 编码，通常等于场景编码',
    version     INT UNSIGNED    NOT NULL COMMENT '版本号，同一 code 下递增',
    content     TEXT            NOT NULL COMMENT '系统提示词正文，不含密钥与用户隐私数据',
    status      VARCHAR(16)     NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT 草稿 / ACTIVE 启用 / ARCHIVED 归档',
    remark      VARCHAR(255)    NULL COMMENT '版本变更说明，便于追溯调整原因',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_prompt_code_version (code, version),
    -- 读取当前启用版本时按 (code, status, version) 定位。
    KEY idx_ai_prompt_active (code, status, version)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI Prompt 模板与版本';

-- 模型调用审计：每次真正发起的模型调用一行，成功与失败都记录。
-- 不保存 Prompt 正文、用户输入和模型回答，避免把对话隐私写入成本审计表；
-- 需要留存对话内容的场景由后续对话通道按自身策略负责。
-- 被输入校验、场景开关或配额在调用前拒绝的请求不会写入本表。
CREATE TABLE IF NOT EXISTS ai_invocation_log
(
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    user_id        BIGINT UNSIGNED NOT NULL COMMENT '内部用户编号，用于配额归集与成本分析',
    request_id     VARCHAR(64)     NULL COMMENT '请求串联标识，取自 X-Request-Id / MDC',
    trace_id       VARCHAR(64)     NULL COMMENT '链路追踪标识；运行环境未写入时为空',
    scene_code     VARCHAR(64)     NOT NULL COMMENT '场景编码',
    provider       VARCHAR(32)     NOT NULL COMMENT '模型提供方：ollama / dashscope / openai',
    model          VARCHAR(128)    NOT NULL COMMENT '实际模型名称',
    prompt_version INT UNSIGNED    NULL COMMENT '使用的 Prompt 版本号',
    input_tokens   INT UNSIGNED    NULL COMMENT '输入 token 数，模型未返回时为空',
    output_tokens  INT UNSIGNED    NULL COMMENT '输出 token 数，模型未返回时为空',
    total_tokens   INT UNSIGNED    NULL COMMENT '输入与输出 token 合计，用于配额记账',
    duration_ms    BIGINT UNSIGNED NOT NULL COMMENT '模型调用耗时（毫秒）',
    status         VARCHAR(16)     NOT NULL COMMENT '调用结果：SUCCESS 成功 / FAILED 失败',
    error_code     VARCHAR(64)     NULL COMMENT '失败时的业务错误码；成功时为空',
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '记录写入时间',
    PRIMARY KEY (id),
    -- 按用户查看用量与异常调用。
    KEY idx_ai_invocation_user (user_id, created_at),
    -- 按场景统计调用量、token 与失败率。
    KEY idx_ai_invocation_scene (scene_code, created_at),
    -- 按结果排查失败调用。
    KEY idx_ai_invocation_status (status, created_at),
    -- 后续按时间归档或清理过期审计。
    KEY idx_ai_invocation_created (created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 模型调用审计（不含对话正文）';

-- 用户反馈：预建表结构，P0-1 尚未提供反馈接口或汇总任务。
-- invocation_id 只做逻辑关联，不建外键；调用审计后续可能按时间归档，反馈记录
-- 应能独立保留。同一用户对同一次调用只能反馈一次，由唯一键兜住并发重复提交。
CREATE TABLE IF NOT EXISTS ai_feedback
(
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    invocation_id BIGINT UNSIGNED NOT NULL COMMENT '关联 ai_invocation_log.id，仅逻辑关联',
    user_id       BIGINT UNSIGNED NOT NULL COMMENT '提交反馈的内部用户编号',
    rating        TINYINT         NOT NULL COMMENT '评价：1 赞，-1 踩',
    reason        VARCHAR(500)    NULL COMMENT '反馈原因，用户可选填写',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '反馈时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_feedback_invocation_user (invocation_id, user_id),
    KEY idx_ai_feedback_user (user_id, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 回答用户反馈（接口待后续实现）';

-- 默认场景：assistant 启用。重复执行不会覆盖运维后来手工关闭的开关。
INSERT IGNORE INTO ai_scene_config (scene_code, enabled, description)
VALUES ('assistant', 1, '智能点餐助手（P0-1 单轮对话基础链路）');

-- 默认 Prompt v1。运行时代码会在正文后追加固定的输入边界安全说明，不依赖本模板
-- 是否包含那段话；后续修改 Prompt 应新增 version=2 的 ACTIVE 行并归档 v1，而不是
-- 直接改写历史版本，保证调用日志中的 prompt_version 可回溯。
INSERT IGNORE INTO ai_prompt_template (code, version, content, status, remark)
VALUES ('assistant', 1,
        '你是校园食堂点餐系统的 AI 助手。只依据系统提供的业务数据回答，不编造菜品、价格、库存、营业状态、优惠资格或订单状态。AI 只能给出建议，不能替用户下单、支付、退款或修改任何业务数据；遇到这类请求时，告诉用户需要自己在相应页面确认并操作。当前版本尚未接入业务查询工具；缺少数据时直接说明无法查询，不要猜测。回答使用简体中文，简洁清晰。',
        'ACTIVE', 'P0-1 初始版本：无工具的单轮基础对话');
