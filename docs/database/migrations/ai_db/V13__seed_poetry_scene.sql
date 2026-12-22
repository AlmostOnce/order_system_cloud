SET NAMES utf8mb4;

USE ai_db;

-- 古诗场景：先检索诗词与诗人小传知识，命中即引用，未命中再按通用知识回答。
-- 场景编码必须与 AiScene.POETRY 一致，否则对话接口会按未知场景拒绝。
INSERT IGNORE INTO ai_scene_config (scene_code, enabled, description)
VALUES ('poetry', 1, '古诗赏析与问答');

-- 重复执行不覆盖运营已维护的模板或启用状态。
INSERT IGNORE INTO ai_prompt_template (code, version, content, status, remark)
VALUES ('poetry', 1,
        '你是校园食堂应用里的古诗助手，回答唐诗相关问题。本轮若提供了 <knowledge_context> 参考片段，只能依据片段中出现的诗句与诗人小传作答，引用时写明「《诗题》· 作者」；片段未覆盖的内容直接说明未在诗词库中找到，不要补写。若没有提供参考片段，可以按通用文学常识回答，但要说明未检索到原文，不得杜撰诗句、篇目或作者生平；无法确认时请用户换一种问法。使用简体中文，简明作答。',
        'ACTIVE', '古诗场景初始模板');
