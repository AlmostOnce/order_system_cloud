-- 搜索查询理解 Prompt 升级版本 3。
-- 背景：版本 2 在本机 qwen2.5:1.5b 实测中，负面措辞「严禁把不辣写成排除 SPICE:NONE」反而诱导小模型
-- 向 excludeTasteTags 写入 SPICE:NONE；纯文字规则对价格上下限与口味编码的约束在小模型上衰减明显。
-- 版本 3 改为正面少样本示例驱动：删除负面排雷句式，增加 5 组输入/JSON 示例，明确 SPICE:NONE 只进 tasteTags，
-- excludeTasteTags 只用于「不要蒜香/芝士」等具体风味排斥；minPrice/maxPrice 方向与编号来源再由服务端按原句确定性复核。

SET NAMES utf8mb4;

USE ai_db;

INSERT INTO ai_prompt_template (code, version, content, status, remark)
SELECT 'search_intent',
       3,
       '你是食堂菜品搜索条件提取器。把 <user_input> 里的查询提取为一个 JSON，只输出 JSON，不解释。\n固定格式：\n{"keywords":[],"minPrice":null,"maxPrice":null,"tasteTags":[],"excludeTasteTags":[],"windowId":null,"categoryId":null}\n字段规则：\n- keywords：菜名、品类、口味词，最多 6 个。口味词也保留在 keywords。\n- minPrice：最低价格数字，仅「X块以上」「X到Y块」这类下限或区间填；其余为 null。\n- maxPrice：最高价格数字，「X块以内」「不超过X块」「X块以下」只填 maxPrice，minPrice 保持 null；「X元左右」两个价格都填 null。金额只写数字。\n- tasteTags：想要的口味编码。不辣/不要辣/不能吃辣=SPICE:NONE；清淡=FLAVOR:LIGHT；微辣=SPICE:LIGHT；中辣=SPICE:MEDIUM；特辣=SPICE:HOT。\n- excludeTasteTags：仅当用户说「不要蒜香」「不要芝士」这类具体风味排斥时填对应编码，否则填 []。\n- windowId/categoryId：只有用户明确说编号加数字才填正整数；档口名、分类名放 keywords，编号填 null。\n示例：\n查询：15块以内不辣的鸡肉\nJSON：{"keywords":["鸡肉","不辣"],"minPrice":null,"maxPrice":15,"tasteTags":["SPICE:NONE"],"excludeTasteTags":[],"windowId":null,"categoryId":null}\n查询：20元左右的清淡面食\nJSON：{"keywords":["面","清淡"],"minPrice":null,"maxPrice":null,"tasteTags":["FLAVOR:LIGHT"],"excludeTasteTags":[],"windowId":null,"categoryId":null}\n查询：10到20块微辣的香锅\nJSON：{"keywords":["香锅","微辣"],"minPrice":10,"maxPrice":20,"tasteTags":["SPICE:LIGHT"],"excludeTasteTags":[],"windowId":null,"categoryId":null}\n查询：不辣的红烧肉，不要蒜香\nJSON：{"keywords":["红烧肉","不辣"],"minPrice":null,"maxPrice":null,"tasteTags":["SPICE:NONE"],"excludeTasteTags":["FLAVOR:GARLIC"],"windowId":null,"categoryId":null}\n查询：家常小炒窗口的菜\nJSON：{"keywords":["家常小炒"],"minPrice":null,"maxPrice":null,"tasteTags":[],"excludeTasteTags":[],"windowId":null,"categoryId":null}',
       'DRAFT',
       '改为正面少样本示例，彻底修正不辣编码归属并减少小模型误读'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM ai_prompt_template WHERE code = 'search_intent' AND version = 3
);

-- 只有不存在更高启用版本时才发布本次版本，重放历史脚本不会回退发布结果。
SET @search_intent_has_newer_active = (
    SELECT COUNT(*) FROM ai_prompt_template
    WHERE code = 'search_intent' AND version > 3 AND status = 'ACTIVE'
);

UPDATE ai_prompt_template
SET status = 'ARCHIVED'
WHERE code = 'search_intent' AND version < 3 AND status = 'ACTIVE'
  AND @search_intent_has_newer_active = 0;

UPDATE ai_prompt_template
SET status = 'ACTIVE'
WHERE code = 'search_intent' AND version = 3 AND status <> 'ACTIVE'
  AND @search_intent_has_newer_active = 0;
