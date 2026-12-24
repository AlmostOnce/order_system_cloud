-- 场景级运行参数下沉：超时、并发、每日配额与思考开关。
--
-- 背景：此前 ai_scene_config 只有 enabled，超时（ai.resilience.total-timeout-ms）、
-- 单用户并发（ai.quota.user-max-concurrency）与场景每日配额（ai.quota.scene-daily-tokens）
-- 都是全局配置，调整任一场景都要改配置文件并重启。本次把三项参数下沉到场景行，
-- 由管理端按场景覆盖；同时预留场景级思考开关。
--
-- 设计要点：
--   1. 三个数值列允许 NULL，表示「沿用全局配置」。这样迁移后既有场景行为完全不变，
--      管理端留空即回到全局默认，不需要在脚本里复制一份全局值到每行。
--   2. thinking_enabled 默认 0（关闭）。当前源码尚未接入模型层思考参数，本次只做
--      落库与管理端展示，避免未评估就改变模型行为与 token 成本。
--   3. 只新增列，不改既有列定义与唯一键，对现有查询与旧代码兼容。
--
-- 全部语句先按 information_schema 判断再执行，重复执行不会报错。
-- 第一条可执行语句固定为 SET NAMES utf8mb4，避免中文注释被客户端按 latin1
-- 解释后形成双重编码乱码；执行时还需带 --default-character-set=utf8mb4。
SET NAMES utf8mb4;

USE ai_db;

-- 场景模型调用总超时（毫秒），NULL 表示沿用 ai.resilience.total-timeout-ms。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE()
                       AND table_name = 'ai_scene_config'
                       AND column_name = 'timeout_ms'),
              'SELECT 1',
              'ALTER TABLE ai_scene_config ADD COLUMN timeout_ms INT UNSIGNED NULL COMMENT ''场景模型调用总超时（毫秒）；NULL 表示沿用 ai.resilience.total-timeout-ms'' AFTER description');
PREPARE ai_scene_config_ddl FROM @ddl;
EXECUTE ai_scene_config_ddl;
DEALLOCATE PREPARE ai_scene_config_ddl;

-- 单用户在该场景的在途并发上限，NULL 表示沿用 ai.quota.user-max-concurrency。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE()
                       AND table_name = 'ai_scene_config'
                       AND column_name = 'max_user_concurrency'),
              'SELECT 1',
              'ALTER TABLE ai_scene_config ADD COLUMN max_user_concurrency INT UNSIGNED NULL COMMENT ''单用户在该场景的在途并发上限；NULL 表示沿用 ai.quota.user-max-concurrency'' AFTER timeout_ms');
PREPARE ai_scene_config_ddl FROM @ddl;
EXECUTE ai_scene_config_ddl;
DEALLOCATE PREPARE ai_scene_config_ddl;

-- 单用户在该场景的每日 token 上限，NULL 表示沿用 ai.quota.scene-daily-tokens。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE()
                       AND table_name = 'ai_scene_config'
                       AND column_name = 'scene_daily_tokens'),
              'SELECT 1',
              'ALTER TABLE ai_scene_config ADD COLUMN scene_daily_tokens BIGINT UNSIGNED NULL COMMENT ''单用户在该场景的每日 token 上限；NULL 表示沿用 ai.quota.scene-daily-tokens'' AFTER max_user_concurrency');
PREPARE ai_scene_config_ddl FROM @ddl;
EXECUTE ai_scene_config_ddl;
DEALLOCATE PREPARE ai_scene_config_ddl;

-- 场景思考模式开关：1 开启、0 关闭。当前仅落库与管理端展示，模型层尚未接入。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE()
                       AND table_name = 'ai_scene_config'
                       AND column_name = 'thinking_enabled'),
              'SELECT 1',
              'ALTER TABLE ai_scene_config ADD COLUMN thinking_enabled TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''场景思考模式开关：1 开启、0 关闭；当前仅落库与展示，模型层尚未接入'' AFTER scene_daily_tokens');
PREPARE ai_scene_config_ddl FROM @ddl;
EXECUTE ai_scene_config_ddl;
DEALLOCATE PREPARE ai_scene_config_ddl;
