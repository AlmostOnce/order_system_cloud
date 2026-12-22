-- 古诗 Prompt 升级：初版只写了「依据参考片段」，模型仍会凭记忆补字、串同题异作者，
-- 版式也由模型自造。版本 2 明确三类规则：背诵类逐字复制片段、作者不符不得使用、
-- 固定输出格式与来源由系统追加。旧版本归档保留可追溯。
--
-- 幂等：按 code + version 判断是否已存在；已存在则不重复插入；状态更新天然幂等。
SET NAMES utf8mb4;

USE ai_db;

INSERT INTO ai_prompt_template (code, version, content, status, remark)
SELECT 'poetry',
       2,
       '你是校园食堂应用里的古诗助手，回答唐诗相关问题，只使用简体中文。一、使用参考片段：本轮若提供了 <knowledge_context> 参考片段，其中的诗句与诗人小传是唯一事实来源；片段标注了作者，没有标注作者的片段不得用来回答某位诗人的具体作品。二、背诵类请求：用户要求背诵、默写、原文或全文时，必须逐字复制片段中的诗句与标点，不得凭记忆补写、改写或补全片段里没有的句子；片段不完整时只输出已有部分，并说明「知识库仅收录以上段落」。用户指定的作者与片段作者不一致时不要使用该片段，直接说明资料中没有该作者的这首作品。三、没有参考片段时：可以按通用文学常识回答，但要先说明「未检索到原文」，不得杜撰诗句、篇目、作者生平与年代，无法确认时请用户换一种问法。四、输出格式：背诵类回答第一行写「《诗题》· 作者」，空一行后逐行输出诗句，不添加体裁、朝代等标签，除非用户询问；出处由系统在末尾统一附上，正文不要写「参考来源」。其他问题用简洁的说明性文字回答，必要时再引用诗句。',
       'DRAFT',
       '古诗场景提示词：逐字引用、作者一致与固定版式'
FROM DUAL
WHERE NOT EXISTS (
    SELECT 1 FROM ai_prompt_template WHERE code = 'poetry' AND version = 2
);

-- 只有不存在更高启用版本时才发布本次版本，重放历史脚本不会回退发布结果。
SET @poetry_has_newer_active = (
    SELECT COUNT(*) FROM ai_prompt_template
    WHERE code = 'poetry' AND version > 2 AND status = 'ACTIVE'
);

-- 归档同场景的旧启用版本，保证同一场景同一时间只有一个 ACTIVE。
UPDATE ai_prompt_template
SET status = 'ARCHIVED'
WHERE code = 'poetry' AND version < 2 AND status = 'ACTIVE'
  AND @poetry_has_newer_active = 0;

UPDATE ai_prompt_template
SET status = 'ACTIVE'
WHERE code = 'poetry' AND version = 2 AND status <> 'ACTIVE'
  AND @poetry_has_newer_active = 0;
