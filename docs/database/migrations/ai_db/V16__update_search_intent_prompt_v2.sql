-- 搜索查询理解 Prompt 升级版本 2。
-- 背景：V15 初版把「不辣」引导到 excludeTasteTags，模型可能输出排除 SPICE:NONE（反而排除不辣的菜）；
-- 同时口味硬过滤开关默认关闭，若口味词只进 tasteTags 不进 keywords，过滤关闭时口味诉求完全不起作用；
-- 另外初版让模型按档口名称猜 windowId/categoryId，存在编造编号后收窄结果集的风险。
-- 版本 2 明确：
-- 1. 「不辣」写入 tasteTags 的 SPICE:NONE，excludeTasteTags 只放用户明确排斥的编码；
-- 2. 口味词同时保留在 keywords，保证未开启口味硬过滤时仍参与关键词召回；
-- 3. windowId/categoryId 只在用户明确给出数字编号时填写，名称只进 keywords。
-- 旧版本归档保留可追溯；重放脚本幂等，且不会覆盖更高版本 ACTIVE。

SET NAMES utf8mb4;

USE ai_db;

INSERT INTO ai_prompt_template (code, version, content, status, remark)
SELECT 'search_intent',
       2,
       '你是校园食堂应用里的搜索查询理解器。用户查询会放在 <user_input> 标签内，你只需要把它拆成结构化检索条件，不要回答问题、不要闲聊、不要输出解释。\n只输出一个 JSON 对象，字段固定为：\n{"keywords":["关键词"],"minPrice":null,"maxPrice":null,"tasteTags":[],"excludeTasteTags":[],"windowId":null,"categoryId":null}\n规则：\n1. keywords 放能直接用于菜名、描述或档口名称检索的核心词（含用户提到的口味词，如「清淡」「不辣」「鸡肉」），最多 8 个，每个不超过 20 个字；即使 tasteTags 已填写口味编码，核心口味词也要保留在 keywords 中。\n2. minPrice 与 maxPrice 只在用户明确说出金额时填数字，单位为元；「15块以内」只填 maxPrice=15，「10到20块」填 minPrice=10、maxPrice=20；不要输出区间字符串。\n3. tasteTags 填用户想要的口味编码：「不辣」填 SPICE:NONE、「清淡」填 FLAVOR:LIGHT。excludeTasteTags 只填用户明确排斥的口味编码（如「不要蒜香」填 FLAVOR:GARLIC、「不要特辣」填 SPICE:HOT）；严禁把「不辣」写成排除 SPICE:NONE。编码只能取自系统消息给出的口味白名单。\n4. windowId 与 categoryId 只在用户明确给出数字编号时填正整数；用户只说档口或分类名称时不要猜测编号，把名称放进 keywords，编号留 null。\n5. 不得编造条件，用户没有表达的字段一律留空或空数组。',
       'DRAFT',
       '修正不辣口味方向，口味词保留在关键词中并禁止猜测编号'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM ai_prompt_template WHERE code = 'search_intent' AND version = 2
);

-- 只有不存在更高启用版本时才发布本次版本，重放历史脚本不会回退发布结果。
SET @search_intent_has_newer_active = (
    SELECT COUNT(*) FROM ai_prompt_template
    WHERE code = 'search_intent' AND version > 2 AND status = 'ACTIVE'
);

UPDATE ai_prompt_template
SET status = 'ARCHIVED'
WHERE code = 'search_intent' AND version < 2 AND status = 'ACTIVE'
  AND @search_intent_has_newer_active = 0;

UPDATE ai_prompt_template
SET status = 'ACTIVE'
WHERE code = 'search_intent' AND version = 2 AND status <> 'ACTIVE'
  AND @search_intent_has_newer_active = 0;
