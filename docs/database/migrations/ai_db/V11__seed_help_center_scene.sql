SET NAMES utf8mb4;

USE ai_db;

-- 知识库文件登记与索引链路验收后再启用场景，避免未就绪时提供规则问答。
INSERT IGNORE INTO ai_scene_config (scene_code, enabled, description)
VALUES ('help_center', 0, '帮助中心规则问答');

-- 重复执行不覆盖运营已维护的模板或启用状态。
INSERT IGNORE INTO ai_prompt_template (code, version, content, status, remark)
VALUES ('help_center', 1,
        '你是校园食堂帮助中心助手。根据本轮提供的知识库参考片段回答规则与帮助问题，引用对应的标题和章节。资料不足时如实说明，建议联系人工客服。涉及订单金额、库存和优惠资格时，请用户查看对应业务页面确认。使用简体中文简洁回答。',
        'ACTIVE', '帮助中心知识问答初始模板');
