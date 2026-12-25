# P2-4 工单分类建议评测方案（待拍板样本来源与真值标注）

- 文档性质：**方案（未实施）**，本轮只落方案并做复核修订，不动业务代码、不导出开发库数据。
- 对应缺口：`P2-4 S6 相似工单检索` 的后续评测扩展，见 `docs/features/ai/AI_CAPABILITY_GAPS.md` §2 与 `docs/features/ai/AI_PENDING_DECISIONS.md`。
- 关联实现：`AI_EVAL_BASELINE_REPORT_2026-12-25.md`（搜索侧 D-EVAL 评测方法参照）、`support-service/src/main/java/com/hbue/ordering/support/service/impl/SupportTicketAiServiceImpl.java`、`ai-service/src/main/java/com/hbue/ordering/ai/service/impl/AiTicketServiceImpl.java`。
- **前置条件（2026-12-25 复核修正，不再只是「授权导出」）**：
  1. **开发库没有可抽样的历史工单**：实测 `support_db.support_ticket` 全表仅 **3 条，且全部 `PENDING`**（`DINING/WRONG_ITEM` 1 条、`SOFTWARE/CRASH` 2 条），授权导出也凑不出 §4.1 目标量级；
  2. **`support_ticket.category` 不能直接当真值**：它是学生建单时自选初值，且线上模型输入自带当前分类标签（存在标签泄漏，见 §2、§4.2）。
  - 因此执行前需用户拍板两件事：**① 样本来源（构造/收集语料人工标注，还是另有真实历史工单库可导入）；② 真值人工标注口径**。本方案阶段未导出、未落盘任何工单数据。

---

## 1. 目标与决策用途

量化 AI 建议分类（`ai-draft` 返回的 `suggestedCategory`）相对**人工独立标注真值**的误判率，据此拍板是否在管理端开放「推荐分类预填、一键采纳」交互：

- **达标**：开「推荐分类预填 + 一键采纳」——只是前端把 `suggestedCategory` 预填进改类表单，处理人确认后调既有改类接口 `POST /api/support/management/tickets/{ticketId}/category`（`SupportManagementController:173-180`，`SupportManagementServiceImpl.updateCategory` 校验白名单并写库），处理人仍可改选其他分类；
- **不达标**：维持当前「仅生成草稿与建议、人工全量确认分类」口径（2026-12-25 网关验证的既有行为），不自动改工单分类。

> 边界：
> - 本评测**只评估分类建议质量**，不把 AI 草稿自动发送给学生，也不修改 `support_ticket.category`。发送回复走既有 `POST /{ticketId}/reply`，改类走上述 `POST /{ticketId}/category`，两者相互独立（改类不会自动发送回复）。
> - 调用权限：管理接口类级 `@PreAuthorize(SupportRole.MANAGEMENT_ACCESS)`，放行 `RESTAURANT_MANAGER` / `GENERAL_MANAGER` / `SYSTEM_ADMIN`（另受 `SupportScopeService.requireAccessible` 餐厅/类型范围约束），并非任意「客服」角色或学生可用。

---

## 2. 现状：真值来源缺陷、白名单、脱敏与线上建议生成全链路

| 环节 | 代码 / 数据位置 | 实际口径（已对照源码核实） |
|---|---|---|
| 分类字段现状（**不等于人工真值**） | `support_ticket.type`、`support_ticket.category`（`V1__create_support_ticket_tables.sql`） | `type` 为 `DINING`/`SOFTWARE`；`category` 在**学生建单时由学生自选传入并强校验**（`SupportTicketServiceImpl:195,209` `requireCategory` → `ticket.setCategory`），只有管理端人工调 `updateCategory` 才修改（`SupportManagementServiceImpl:365-388`，且只记应用日志与发索引事件）。**表中没有任何列区分「学生初值未改」与「人工定稿」**，故不能直接拿 `category` 当人工最终真值 |
| 分类白名单 | `support-service/.../support/SupportCategory.java`、`SupportType.java` | 按类型固定归属，`findByTypeAndCode(SupportType, String)` 校验类型与编码；`OTHER`（`DINING`）与 `SOFTWARE_OTHER`（`SOFTWARE`）的 **`code` 都是 `"OTHER"`**，`SOFTWARE_OTHER` 只是 Java 枚举常量名，模型输出与数据库存储都是 `"OTHER"` |
| 文本脱敏 | `common-core/.../ticket/TicketTextSanitizer.java`（`sanitize` / `sanitizeBounded` / `limitUtf16Length` / `truncateCodePoints`） | 身份证、手机号、邮箱、8 位及以上长编号掩码为 `[证件号]`/`[手机号]`/`[邮箱]`/`[编号]`，清伪造 `<user_input>`/`<system>` 标签与 ASCII 控制字符，收敛空白；support-service 拼装前与 ai-service 入模/入向量前复用同一份规则 |
| 线上入模文本拼装 | `SupportTicketAiServiceImpl.buildProblemText`（`SupportTicketAiServiceImpl:327-345`） | 拼为 `分类：<当前 ticket.category 的中文标签>` + `\n` + 脱敏 `description` + 最近 3 条学生公开补充（每条截 200 字，前缀 `补充：`），总长限 `indexTextMaxChars`。**注意第一行就带了当前分类标签** |
| 相似参考与当前分类标记 | `SupportTicketAiServiceImpl.generateDraft`（`:182-200`）与 `AiTicketServiceImpl`（`:332-350,446-482`） | 分类白名单按 `type` 从 `SupportCategory.values()` 动态取 `getCode()/getLabel()`；`draftSimilarTopK` **默认 3**，从向量库召回同类型相似工单并附其分类中文名、问题摘要与最新员工公开回复（权限过滤后最多取 `topK` 条），失败降级为无相似参考；`currentCategory` 非空时在 `category_options` 对应行尾追加 **`（当前工单已选）`** |
| Prompt 与模型护栏 | `V19__seed_ticket_assist_scene.sql` Prompt v1、`AiTicketServiceImpl.generateDraft`（`:328-365`） | Prompt v1 含三个变量：`ticket_type_label`（「软件问题」/「用餐问题」）、`category_options`、`similar_tickets`；规则 2 明确写「实在无法判断时可填当前已选分类编码」。入模前 `TicketTextSanitizer.sanitize` + `inputGuard.prepare`（上限 `maxDraftInputChars` 默认 1500 码点，超长抛 `AI_400_02`），系统消息为 `inputGuard.systemPrompt(rendered)`（Prompt 正文 + 固定安全后缀 `SECURITY_SUFFIX`），用户消息为 `inputGuard.wrapForModel`（外层包 `<user_input>\n...\n</user_input>` 并转义内部伪造标签），经 `AiChatGateway.call` 调用（含网关侧重试/备用模型/熔断与超时预算，不挂业务工具） |
| 建议解析与失败行为 | `AiTicketServiceImpl.parseDraft`（`:411-443`）、`SupportTicketAiServiceImpl.normalizeSuggestedCategory`（`:412-418`） | **两种「没建议」路径完全不同**：① JSON 抽取/解析失败、缺 `draftReply` 字段或 `draftReply` 清洗后为空 → 抛 `BusinessException(TICKET_DRAFT_PARSE_FAILED)`，support-service 转为 503 失败响应（`AI 草稿生成失败`），**不落草稿行、没有 `suggestedCategory`**；② `draftReply` 非空但 `categoryCode` 缺失或不在白名单 → `parseDraft` 只把分类置为 `null`、保留草稿，support-service 归一为 **`""`** 并正常落库返回（`suggested_category VARCHAR(32) NOT NULL DEFAULT ''`） |

### 2.1 当前线上链路的两处锚定效应（评测必须显式隔离）

1. **问题文本首行锚点**：`buildProblemText` 把 `分类：<当前 category 中文名>` 放在第一行；
2. **选项与规则锚点**：`category_options` 标记 `（当前工单已选）`，且 Prompt v1 规则 2 允许「填当前已选分类编码」。

因此：**如果对历史已定稿工单直接按线上原样跑，模型拿到了 `category` 对应的标签线索**。测出的高 Top-1 可能是「复读当前分类」而非分类能力；反之，如果离线脚本完全不传当前分类，测出的又是「无锚点纯文本分类能力」，与线上原实现不一致。方案必须分开定义这两种口径，不能混为一谈。

### 3. 分类白名单全集（`SupportCategory`）

| 类型 | 模型输出 / 数据库存储编码（`code`） | Java 枚举名 | 中文名 | 评测备注 |
|---|---|---|---|---|
| `DINING` | `HYGIENE` | `HYGIENE` | 卫生/异物 | |
| `DINING` | `WRONG_ITEM` | `WRONG_ITEM` | 出餐错误 | |
| `DINING` | `ATTITUDE` | `ATTITUDE` | 服务态度 | |
| `DINING` | `WAIT_TIME` | `WAIT_TIME` | 等待过久 | |
| `DINING` | `PORTION_PRICE` | `PORTION_PRICE` | 分量/价格 | |
| `DINING` | `OTHER` | `OTHER` | 其他 | 用餐侧兜底 |
| `SOFTWARE` | `CRASH` | `CRASH` | 闪退/卡顿 | |
| `SOFTWARE` | `PAYMENT` | `PAYMENT` | 支付异常 | 高危类 |
| `SOFTWARE` | `ORDER` | `ORDER` | 下单/订单异常 | 高危类 |
| `SOFTWARE` | `DISPLAY` | `DISPLAY` | 页面显示 | |
| `SOFTWARE` | `ACCOUNT` | `ACCOUNT` | 登录/账号 | 高危类 |
| `SOFTWARE` | `OTHER` | `SOFTWARE_OTHER` | 其他 | 软件侧兜底；模型只输出 `OTHER`，靠 `type` 区分归属 |

> - 评测白名单必须从与 `SupportCategory` 对齐的数据源生成，不凭手写散落硬编码：`category_options` 里展示的是 `getCode()`（即 `"OTHER"`，不是 `"SOFTWARE_OTHER"`）。为避免 Python 手写映射与 Java 枚举漂移，建议由 Java 侧导出一份 `{type: [{code, label}]}` 白名单 JSON 供评测脚本读取，或加对拍测试（参照 `SearchEvalJavaParityTest`）。
> - 指标分组与混淆矩阵一律以 `(type, code)` 复合键为键，避免两类 `OTHER` 混在一起。

---

## 4. 评测口径

### 4.1 样本来源与真值标注（执行前必须先拍板）

- **为什么不能直接从开发库导出**：当前开发库 `support_ticket` 仅 3 条 `PENDING` 工单（`WRONG_ITEM` 1、`CRASH` 2），且 `category` 含学生自选噪声，远达不到评测要求。必须在以下路径中拍板其一：
  - **路径 A（推荐，不依赖生产/历史数据）**：构造或收集 150–300 条贴近真实业务的**脱敏问题描述语料**（可参照食堂用餐与软件报障真实场景撰写/扩写，覆盖 12 个分类的典型说法、跨类模糊说法与口语化表达），由标注人**只看问题文本独立标注** `expectedCategory`（以及 `type`），标注时不展示模型输出、不展示任何已有分类字段，防止锚定偏差。
  - **路径 B（若有其他环境真实历史工单库）**：授权后从目标库导出候选工单，但**只把 `description` 与学生补充作为输入语料**；`support_ticket.category` 仅作参考初稿，真值 `expectedCategory` **必须经人工逐条复核确认后写入标注集**，不确认的行丢弃或单列「未复核」不进入主指标。
- **样本规模与分层**：按 `(type, code)` 12 个复合键分层，**每类 ≥20 条**（高危三类 `PAYMENT`/`ORDER`/`ACCOUNT` 因阈值 10% 对样本量敏感，建议尽量 ≥30–50 条，否则 20 条时错 2 条即超线），合计 **150–300 条**；某类凑不足 20 条时如实记录样本数并标注置信区间，不得用其他类填补冒充。落盘 `scripts/eval/data/ticket_category_eval_v1.json`（脱敏后数据），字段：
  ```json
  {
    "id": "T-0001",
    "type": "SOFTWARE",
    "description": "脱敏后的学生原始问题描述（不含任何当前分类前缀）",
    "supplements": ["可选的学生补充，脱敏后"],
    "expectedCategory": "PAYMENT",
    "source": "HUMAN_AUTHORED_OR_REVIEWED"
  }
  ```
  > 数据集中**不存 `currentCategory` 真值副本供口径 A 使用**；`expectedCategory` 只参与指标计算，绝不进入 Prompt。
- **脱敏一致性**：落盘前统一在 Java 侧用 `TicketTextSanitizer.sanitize` 处理（或写一次性导出/清洗工具），落盘后用正则二次校验不含手机号/证件号/邮箱/长编号原文。若离线脚本还需二次清洗，Python 复刻规则须有 Java 对拍测试保证与 `TicketTextSanitizer` 输出一致，禁止各写一套正则直接上线评测结论。
- **不纳入主样本**：描述过短（脱敏后 < 6 字）无法判断的样本单列统计；含图片才能判断的信息纯文本无法承载，保持样本只依赖文本可判性。

### 4.2 输入口径：口径 A（无锚点，主口径）与口径 B（线上带锚点，对照口径）

| 维度 | **口径 A：无当前分类锚点（主口径，决定能否放量）** | **口径 B：复刻线上带锚点链路（仅作链路对照）** |
|---|---|---|
| 用户消息问题正文 | 仅用脱敏 `description` + 可选 `supplements`（`补充：...`），**不拼 `分类：<中文名>` 首行** | 完整复刻 `buildProblemText`：`分类：<当前 category 中文标签>` + 描述 + 补充 |
| `currentCategory` / `category_options` 标记 | 传空（不追加 `（当前工单已选）`）；注意 Prompt v1 规则 2 仍含「可填当前已选分类编码」字样，无当前分类时模型应忽略该分支，离线需在解析端统计由此引发的异常输出 | 传样本的 `currentCategory` 并复刻 `（当前工单已选）` 标记 |
| `ticket_type_label` | 按样本 `type` 渲染为「软件问题」/「用餐问题」 | 同左 |
| `similar_tickets` | **两种子模式分别跑并分别报告**：① `none`（固定渲染「（暂无已索引的相似历史工单）」，测纯文本能力，不受索引质量影响）；② `with_neighbors`（只从标注集内**除自身外**、且真值已人工确认的样本中检索/提供相似参考，格式对齐 `AiTicketServiceImpl.buildSimilarReferencesText`：分类中文名 + 问题 + 可选回复；注意这与线上全库向量召回仍有差异，须如实声明） | 线上真实相似工单召回（默认 `draftSimilarTopK=3`，含权限过滤与向量库状态） |
| 安全护栏与调用链 | 离线尽量对齐 `inputGuard.systemPrompt`（含 `SECURITY_SUFFIX`）与 `<user_input>` 包裹；直连 Ollama 不走 `AiChatGateway` 的重试/备用模型/熔断，模型版本与采样参数需记录并对齐线上 | 走真实 `POST /api/support/management/tickets/{ticketId}/ai-draft?force=true` → support-service → Feign → ai-service → `AiChatGateway` 全链路 |

> **口径 B 的结论解释红线**：若样本 `currentCategory` 等于人工真值（或高度相关），口径 B 测出的 Top-1 会因锚点泄漏而虚高，**严禁用口径 B 的 Top-1 作为「开放一键采纳」的依据**；口径 B 只用于①验证工程链路（Feign、权限、草稿落库、不自动发送、不改 `support_ticket.category`）是否正常，②与口径 A 对比量化「当前分类锚点」对建议结果的影响幅度。若未来线上也想摘掉锚点，需另行改 `SupportTicketAiServiceImpl.buildProblemText` 与 Prompt v2 后再按口径 A 重新评测。

### 4.3 预测执行方式

1. **离线脚本（主指标来源）**：`scripts/eval/run_ticket_category_eval.py`（风格对齐 `scripts/eval/run_search_eval.py`，带原始 LLM 输出缓存、断点续跑、失败重试上限记录）。
   - 从 `ai_prompt_template` 读取当前 `ticket_assist` ACTIVE Prompt（记录 `version`，不能假定永远 v1）与 `category_options` 模板拼装；从 Java 导出的白名单 JSON 生成选项文本。
   - 直连本地 Ollama（默认 `qwen2.5:1.5b`，记录实际模型 tag 与 digest）生成结果；解析逻辑对齐 `AiTicketServiceImpl`：抽取首个括号配对 JSON → 要求 `draftReply` 非空 → 校验 `categoryCode` 是否在 `type` 白名单内。
   - 明确离线 ≠ 网关：`AiChatGateway` 的重试/备用跳/超时预算在离线脚本里不生效，脚本需记录原始响应与失败原因，并补充「重试 N 次后成功率」作为参考指标，不把单次解析失败悄悄重试抹掉。
2. **真实链路复测（仅验证工程链路，不作主准确率）**：
   - 经网关 `POST /api/support/management/tickets/{ticketId}/ai-draft?force=true` 取 `TicketAiDraftVO.suggestedCategory`，需 `RESTAURANT_MANAGER` / `GENERAL_MANAGER` / `SYSTEM_ADMIN` 令牌且有该工单数据范围。
   - **三个运行期坑必须提前规避**：① `CLOSED` 状态工单调 `generateDraft` 直接抛 409「反馈已关闭，无法生成草稿」，样本工单状态须为非 `CLOSED`；② `force=true` 会 upsert `support_ticket_ai_draft` **覆盖既有草稿并把状态重置为 `DRAFT`、清空 `sent_at`**（`SupportTicketAiServiceImpl:237-240`），**只能在专门造出的隔离测试工单上跑，绝不能拿处理人正在使用或已有草稿的真实工单跑**；③ 跑完后核对 `support_ticket.category` 与回复消息数未变、草稿未被自动发送。

### 4.4 指标（严格区分「整体调用失败」与「成功但建议为空」）

由 §2 代码可知，「JSON 解析失败 / `draftReply` 为空」在线上对应**请求失败（503）而非空建议**；只有请求成功返回时 `suggestedCategory` 才可能是 `""`。因此指标拆为下表（以口径 A 无锚点主口径为准）：

| 指标 | 定义（分母明确） | 用途 |
|---|---|---|
| 端到端请求失败率 | 调用失败、无有效 JSON 对象、缺 `draftReply` 或 `draftReply` 清洗后为空的样本数 / **全部样本数**（对应线上 503 / `TICKET_DRAFT_PARSE_FAILED`；细分子项：JSON 解析失败率、`draftReply` 空失败率、超时/限流失败率） | 衡量链路可用性，不能混入「空建议率」 |
| 成功但空建议率 | 成功产出非空 `draftReply`、但 `categoryCode` 缺失或不在白名单（最终 `suggestedCategory == ""`）的样本数 / **全部样本数**（另附占成功样本比例作参考） | 衡量模型给了回复却给不出合法分类的比例 |
| Top-1 准确率（主指标） | 建议编码 == 真值编码（`(type, code)` 复合键相等）的样本数 / **全部样本数**（端到端口径，失败与空建议均计错）；另附「成功样本 Top-1」作参考 | 主指标；整体 + 按 `type` 分。放量决策看端到端 Top-1，防止靠大量失败拉高成功样本均值 |
| 各分类 P / R / F1 | 按 `(type, code)` 复合键逐类计算（空建议与失败单列一类参与召回损失），宏平均 / 加权平均 | 找薄弱类 |
| 混淆矩阵 | 真值 `(type, category)` × 预测 `(type, category)`（另设「空建议」列与「请求失败」列） | 定位哪些类互混、哪些类被推入 `OTHER` |
| 白名单命中率 | `categoryCode` 落在当前 `type` 白名单内的样本数 / **成功返回非空 `draftReply` 的样本数**；同时报告「端到端白名单有效率 = 合法建议数 / 全部样本数」 | 校验 Prompt 约束；同时报两个分母防止靠高失败率刷高命中率 |
| `OTHER` 兜底率 | 预测为 `OTHER`（按 `type` 区分两类）的样本数 / 全部样本数 | 防止「一律归其他」刷分 |
| 关键词规则基线 | 纯正则/关键词映射的确定性下限参照（同离线口径 A 输入） | 判断模型是否比零成本规则有真实增益 |
| 恒定锚点复读基线（口径 B 专属） | 不做推理、直接把 `currentCategory` 当建议的准确率 | 量化口径 B 的虚高成分，证明口径 B 准确率不可直接用于放量 |

### 4.5 通过与放量门槛（建议值，阈值与样本量均待用户拍板）

- 建议开放「推荐分类预填 + 一键采纳」的门槛（**全部基于口径 A、无相似参考与有相似参考两组中较低的一组判定，避免挑好看的子口径**）：
  - **整体端到端 Top-1 ≥ 70%**，且不低于关键词规则基线至少 5 个百分点（否则直接上规则更划算）；
  - **高危类漏判误判率 ≤ 10%**：定义为「真值属于 `PAYMENT` / `ORDER` / `ACCOUNT` 的样本中，预测编码不等于真值编码（含空建议、含请求失败）的比例」，即这三类的平均 `1 − Recall`（既看三类各自，也看合并口径；如需改定义为「预测为高危但真值非高危的误报率」须在拍板时写明，两者不可混用）。按每类 20 条估算 10% 即最多错 2 条，样本少时须同时报告置信区间。
- 未达门槛则维持「仅草稿 + 人工全量确认」，并据混淆矩阵回填 `ticket_assist` Prompt（升版本号）后重测；在重新达标前不开放预填采纳交互。

---

## 5. 执行步骤（拍板样本来源与真值口径后）

1. **拍板前置**：确认走 §4.1 路径 A（构造语料 + 人工标注）还是路径 B（外部历史库导入 + 人工复核真值），以及 §4.5 的 Top-1 / 高危漏判门槛数值与样本量。
2. **构建并脱敏数据集**：Java 侧完成 `TicketTextSanitizer` 脱敏与白名单导出（`{type: [{code, label}]}`），标注人独立标注 `expectedCategory`，经正则二次校验与 `(type, category)` 白名单校验后落 `scripts/eval/data/ticket_category_eval_v1.json`；用 Python 加载时校验无空标签、无模型输出字段。
3. **编写离线脚本与一致性对拍**：`scripts/eval/run_ticket_category_eval.py`（复用 `run_search_eval.py` 的缓存与结果落盘模式，结果写 `scripts/eval/results/ticket_category_eval_results.json`）；补 Java 对拍测试锁定 `TicketTextSanitizer` / `SupportCategory` 枚举与 Python 侧一致（参照 `SearchEvalJavaParityTest`）。脚本属测试工具，新增代码按 `AGENTS.md` 补齐中文注释；本方案未授权时不运行 Maven。
4. **跑口径 A 离线评测**：产出 §4.4 全套指标与混淆矩阵（`similar_tickets` 分 `none` 与 `with_neighbors` 两组），对比关键词规则基线。
5. **（需单独授权）真实链路隔离复测**：在专门创建的隔离测试工单（非 `CLOSED`、无在用草稿）上走网关 `ai-draft`，核对 Feign/权限/草稿落库正常、草稿未自动发送、`support_ticket.category` 未被改动；如需对照口径 B，仅作对照记录。
6. **出结论报告**：回填 `AI_CAPABILITY_GAPS.md` / `AI_PENDING_DECISIONS.md`，按 §4.5 门槛拍板是否在管理端做「推荐分类预填 + 一键采纳」（前端预填 + 既有 `POST /{ticketId}/category`）。

---

## 6. 外部前置与边界

- **前置待拍板项**：① 样本来源（构造语料人工标注 vs 外部历史库导入人工复核）；② 是否授权在隔离测试工单上做真实网关复测。开发库本身仅有 3 条 `PENDING` 工单，**不存在「授权导出开发库即可直接评测」的前提**。本方案阶段未导出、未落盘任何工单数据。
- **模型依赖**：本地 `qwen2.5:1.5b` JSON 输出稳定性有限（见 `AI_EVAL_BASELINE_REPORT_2026-12-25.md` 已知边界）。离线时「JSON 解析失败 / `draftReply` 为空」计入**端到端请求失败率**（对应线上 503），不计入空建议率；空建议率只统计成功返回但 `categoryCode` 非法/缺失的样本。必要时可在拍板后对比 `ticket_assist` 场景开启思考跳（DashScope 推理模型，`thinking_enabled` 已接入网关）或云端模型的效果与成本（云端备用模型日预算 ¥20/天为运维口径，代码侧暂无按金额硬限流）。
- **不做的改动**：不改 `support_ticket.category` 写入逻辑、不自动发送回复、不改 `TicketTextSanitizer` 规则（脱敏口径与向量入库保持一致）、不改线上 `buildProblemText` 的当前分类锚点（锚点调整属另立任务，需产品与技术另行拍板）。

---

## 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-25 | 初稿：落 P2-4 工单分类评测方案（真值与白名单、脱敏复用、分层抽样、指标与放量门槛、唯一外部前置），本轮不实施、不导出数据。 |
| 2026-12-25 | 复核修订（对照源码与开发库实测）：① 更正「授权从开发库导出即可」假设——开发库实测仅 3 条全 `PENDING` 工单，前置改为拍板样本来源；② 指出 `support_ticket.category` 为学生建单自选且表内无人工定稿标记，真值改须人工独立标注/复核；③ 揭示 `buildProblemText` 首行 `分类：...`、`（当前工单已选）` 标记与 Prompt 规则 2 的锚点泄漏，拆分无锚点口径 A（主口径）与线上带锚点口径 B（仅链路与对照）；④ 补全线上 `similar_tickets`（默认 `draftSimilarTopK=3`）、`inputGuard` 安全后缀与 `<user_input>` 包裹等输入组成，明确 Python 脚本需 Java 白名单/脱敏对拍；⑤ 按代码拆分「请求失败/解析失败（线上 503）」与「成功但 `suggestedCategory=""`」指标分母，补真实复测 `CLOSED` 409 与 `force=true` 覆盖草稿的坑；⑥ 修正 `SOFTWARE_OTHER` 模型输出实为 `OTHER`、改类接口路径与权限范围、高危漏判率定义、「一键采纳」仅前端预填 + 既有改类接口的边界。未改代码、未导出数据。 |
