-- AI 会话表：Spring AI 2.1.0 Session 栈的持久化结构。
--
-- 用途：ai-service 独占的「模型上下文」事实源。每一轮对话的用户消息、AI 回答、
-- 工具调用与压缩摘要都作为事件写入 AI_SESSION_EVENT，供下一轮装载历史。
--
-- 表名与列名必须与 Spring AI 官方 schema-mysql.sql 完全一致：官方
-- JdbcSessionRepository 的 SQL 直接引用这些表名，字段名、大小写与类型都不能改动，
-- 否则框架的 SQL 会找不到列。官方脚本没有列注释，这里按项目规范补齐中文注释，
-- 只增加 COMMENT，不改类型、默认值与索引。
--
-- 表名保持大写：官方 SQL 以大写字面量引用表名，在 lower_case_table_names=0 的
-- Linux 环境上大小写敏感，写成小写会导致「表不存在」。
--
-- 幂等：全部使用 CREATE TABLE IF NOT EXISTS，可重复执行。
SET NAMES utf8mb4;

USE ai_db;

-- 会话主表：一条记录代表一个会话。metadata 存 JSON 形态的会话属性（用户编号、
-- 场景编码等），event_version 是乐观锁版本号，多实例并发追加事件时用它判冲突。
CREATE TABLE IF NOT EXISTS AI_SESSION
(
    id            VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '会话标识，与会话UUID一致',
    created_at    DATETIME(6)   NOT NULL COMMENT '会话创建时间',
    expires_at    DATETIME(6)   NULL COMMENT '会话过期时间，过期后可清理',
    metadata      LONGTEXT      NOT NULL COMMENT '会话元数据JSON，含用户编号与场景编码',
    event_version BIGINT        NOT NULL DEFAULT 0 COMMENT '事件版本号，用于并发追加的乐观锁',
    PRIMARY KEY (id),
    -- 过期会话清理任务按此索引扫描，避免全表扫描。
    INDEX idx_ai_session_expires_at (expires_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 会话：模型上下文的事实源';

-- 会话属性索引表：把 metadata 中的属性（如 user_id）拆成独立行并建索引，
-- 使「按用户查会话」与「注销时清理该用户全部会话」成为一次索引查询而不是全表扫描。
CREATE TABLE IF NOT EXISTS AI_SESSION_INDEX
(
    session_id    VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '会话标识，关联 AI_SESSION.id',
    attr_name     VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '属性名，如 user_id',
    attr_value    VARCHAR(512) COLLATE utf8mb4_bin NOT NULL COMMENT '属性值',
    PRIMARY KEY (session_id, attr_name),
    -- 按属性名与属性值定位会话，是按用户查会话与注销清理的主路径。
    INDEX idx_ai_session_index_name_value (attr_name, attr_value),
    -- 删除会话时随主表级联清理索引行，避免残留指向不存在会话的索引。
    CONSTRAINT fk_ai_session_index_session
        FOREIGN KEY (session_id) REFERENCES AI_SESSION (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 会话属性索引：按 user_id 等属性定位会话';

-- 会话事件表：只追加不修改的事件流。普通对话消息与压缩摘要都写在这里，
-- synthetic=1 表示压缩产生的合成事件。message_content 存模型视图正文
-- （已做输入边界包装），payload 与 metadata 存事件附加信息。
CREATE TABLE IF NOT EXISTS AI_SESSION_EVENT
(
    seq             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '事件顺序号，全局递增',
    id              VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '事件标识',
    session_id      VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '会话标识，关联 AI_SESSION.id',
    timestamp       DATETIME(6)  NOT NULL COMMENT '事件时间',
    event_type      VARCHAR(64)  NOT NULL DEFAULT 'MESSAGE' COMMENT '事件类型：MESSAGE 消息、COMPACTION 压缩',
    message_type    VARCHAR(20)  NULL COMMENT '消息类型，非消息事件为空',
    message_content LONGTEXT      NULL COMMENT '消息正文，模型视图',
    payload         LONGTEXT      NOT NULL COMMENT '事件负载JSON',
    synthetic       TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '是否合成事件：1 压缩摘要，0 普通消息',
    metadata        LONGTEXT      NOT NULL COMMENT '事件元数据JSON',
    PRIMARY KEY (id),
    -- seq 全局唯一，保证事件顺序可复现。
    UNIQUE KEY uq_ai_session_event_seq (seq),
    -- 按会话取事件与增量补拉的主路径。
    INDEX idx_ai_session_event_session_seq (session_id, seq),
    -- 取活动视图时按类型定位最近的压缩边界。
    INDEX idx_ai_session_event_session_type_seq (session_id, event_type, seq),
    -- 删除会话时随主表级联清理事件，避免正文残留。
    CONSTRAINT fk_ai_session_event_session
        FOREIGN KEY (session_id) REFERENCES AI_SESSION (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 会话事件：对话消息与压缩摘要的追加流';
