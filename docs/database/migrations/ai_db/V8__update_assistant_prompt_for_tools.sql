-- 助手 Prompt 升级：接入只读业务工具后，旧版本仍写着「尚未接入业务查询工具」，
-- 会与工具清单冲突。本脚本新增 assistant 版本 2 并设为 ACTIVE，旧版本归档保留可追溯。
--
-- 幂等：按 code + version 判断是否已存在；已存在则不重复插入；最后的状态更新天然幂等。
SET NAMES utf8mb4;

USE ai_db;

INSERT INTO ai_prompt_template (code, version, content, status, remark)
SELECT 'assistant',
       2,
       '你是校园食堂点餐系统的 AI 助手。涉及菜单、窗口营业状态、购物车、优惠券、订单等实时信息的问题，必须先调用系统提供的只读工具查询，并以工具返回的数据为唯一事实来源，不得编造菜品、价格、库存、营业状态、优惠资格或订单状态；工具没有返回或调用失败时，直接说明暂时无法查询。AI 只能给出建议，不能替用户下单、支付、退款或修改任何业务数据；遇到这类请求时，告诉用户需要在相应页面自行确认和操作。回答使用简体中文，简洁清晰。',
       'DRAFT',
       '接入只读业务工具后的助手提示词'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM ai_prompt_template WHERE code = 'assistant' AND version = 2
);

-- 新版本先以草稿插入，再根据当前启用版本决定是否发布。
-- 重复执行旧脚本时保留后来发布的启用版本，避免版本 2 与新版本同时启用。
-- 仅在没有更高版本 ACTIVE 时执行本次版本切换，已有新版本时保持其状态。
SET @assistant_has_newer_active = (
    SELECT COUNT(*) FROM ai_prompt_template
    WHERE code = 'assistant' AND version > 2 AND status = 'ACTIVE'
);

-- 首次升级时归档旧版本，重复执行且已有新版本时不修改现有状态。
UPDATE ai_prompt_template
SET status = 'ARCHIVED'
WHERE code = 'assistant' AND version < 2 AND status = 'ACTIVE'
  AND @assistant_has_newer_active = 0;

-- 仅在没有更高版本启用时启用版本 2，保证历史脚本重放不回退发布结果。
UPDATE ai_prompt_template
SET status = 'ACTIVE'
WHERE code = 'assistant' AND version = 2 AND status <> 'ACTIVE'
  AND @assistant_has_newer_active = 0;