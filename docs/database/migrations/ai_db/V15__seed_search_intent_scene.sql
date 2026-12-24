SET NAMES utf8mb4;

USE ai_db;

-- 搜索查询理解场景：把学生的一句自然语言查询解析成关键词、价格区间、口味标签与范围条件。
-- 场景编码必须与 AiScene.SEARCH_INTENT 一致，否则查询理解接口会按未知场景拒绝。
INSERT IGNORE INTO ai_scene_config (scene_code, enabled, description)
VALUES ('search_intent', 1, '搜索查询理解');

-- 初始模板：只输出结构化 JSON；口味编码由服务端在运行时追加白名单，避免模板与代码词表漂移。
-- 重复执行不覆盖运营已维护的模板或启用状态。
INSERT IGNORE INTO ai_prompt_template (code, version, content, status, remark)
VALUES ('search_intent', 1,
        '你是校园食堂应用里的搜索查询理解器。用户查询会放在 <user_input> 标签内，你只需要把它拆成结构化检索条件，不要回答问题、不要闲聊、不要输出解释。\n只输出一个 JSON 对象，字段固定为：\n{"keywords":["关键词"],"minPrice":null,"maxPrice":null,"tasteTags":[],"excludeTasteTags":[],"windowId":null,"categoryId":null}\n规则：\n1. keywords 只保留能直接用于菜名或描述检索的词，最多 8 个，每个不超过 20 个字；没有就留空数组。\n2. minPrice 与 maxPrice 只在用户明确说出金额时填写，单位为元；用户只说上限时只填 maxPrice。\n3. tasteTags 与 excludeTasteTags 只能使用系统消息中给出的口味编码；用户表示「不辣」时填 excludeTasteTags 的对应编码，表示「清淡」等口味时填 tasteTags。\n4. windowId 与 categoryId 只在用户明确点名档口或分类时填写，填数字；无法确定时填 null。\n5. 不得编造条件，用户没有表达的字段一律留空或空数组。',
        'ACTIVE', '搜索查询理解初始模板');
