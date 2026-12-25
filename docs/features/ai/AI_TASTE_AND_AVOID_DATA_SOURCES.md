# 商品口味与用户忌口的数据链路及职责边界

- 文档性质：**数据链路与口径说明**（本轮只梳理与定口径，不动代码、不建表、不改数据）。
- 对应讨论：2026-12-25 关于「忌口之前不是有店主自定义每个菜品的规格吗」「商品口味应该由店主提供吧」的核对结论；2026-12-25 二次复核补严软过滤边界与 L3 作用范围。
- 一句话结论：**商品口味 = 店主侧，链路早就建好；忌口 = 用户侧，方向相反。两者当前都不需要新建表。**

---

## 1. 两个方向不要混淆

| 维度 | 归属方 | 语义 | 事实源 | 是否需新建表 |
|---|---|---|---|---|
| 商品口味 | **店主 / 运营** | 这道菜有哪些可选口味（辣度、甜度、温度、风味），以及哪些是换规格也避不开的固定口味 | 店主在管理端自定义的规格组/选项（V12） | **否**（已建好） |
| 用户忌口 | **顾客 / 用户** | 这个人不吃某类食材或口味（如「不吃香菜」「不吃辣」） | 用户侧显式表达，非商品属性 | **否**（已有规范落点，但有联动清理与作用范围边界，见 §3.2） |

「店主自定义每个菜品的规格」正是**商品口味**的事实源；把规格当成**忌口**来源会把方向弄反——某道菜提供「微辣/中辣/特辣」选项，说明的是这道菜的口味可选项，不能推断某个用户忌不忌辣。

---

## 2. 商品口味：店主侧，链路已完整落地

### 2.1 事实源与归一化链路

```
店主在管理端配置菜品规格
  → product_specification_groups / product_specification_options（V12，含 status 启停；组名列名为 name）
  → product-service 快照构建 ProductSearchSourceServiceImpl.tasteProfile(...)
  → TasteTagVocabulary.normalize(groupName, optionName)  // 受控词表，版本 taste-vocab-v1
  → ES 菜单文档 MenuProductDocument：tasteTags / mandatoryTasteTags
  → search-service 搜索过滤（search.hybrid.taste-filter-enabled，默认 true）
```

- **受控词表**：`product-api/.../TasteTagVocabulary.java`，维度仅 4 个——`SPICE`（辣度）、`SUGAR`（糖度）、`TEMP`（温度）、`FLAVOR`（风味）。**组名匹配规则分两类**：
  - `SPICE` / `SUGAR` / `TEMPERATURE` 走**组名子串匹配**：`group.contains("辣")`（或组名为「口味」且选项命中辣度别名）→ 辣度；`contains("糖") || contains("甜")` → 糖度；`contains("温") || contains("冰")` → 温度；
  - `FLAVOR` 只对**组名白名单** `FLAVOR_GROUPS = {口味, 风味, 酱料, 酱汁, 蘸料, 口味选择}`（精确相等）生效，别名共 18 个（原味、清淡、香辣、酸辣、麻辣、蒜香、葱香、酱香、咖喱、孜然、黑椒、椒盐、五香、烧烤、番茄、酸甜、芝士、咸蛋黄）。
  - **未知商家自由文本一律忽略，不做猜测**；词表语义、组名规则或别名变更须递增 `VERSION`（该版本同时被搜索意图缓存校验，版本不一致旧缓存失效）。
- **`tasteTags` vs `mandatoryTasteTags`**：`tasteTags` 是全部启用规格选项归一化后的口味编码（用于**包含**过滤，如「来点微辣的」）；当某个启用规格组（非空选项）的全部选项都能识别且归一化为**同一个**标签时，说明用户无法通过换选项避开该口味，该标签进入 `mandatoryTasteTags`（用于**排除**过滤，如「不要辣」）。`mandatoryTasteTags` 始终是 `tasteTags` 的子集。注意：组内任一选项未识别或空选项组都不产生固定口味。
- **搜索侧口径（包含与排除必须分开看）**：
  - **包含类 `tasteTags`**：`search.hybrid.taste-filter-enabled=true` 时按 ES `terms` 硬过滤，但执行前先探测 `coveredTasteTags`（索引中有覆盖的包含标签集合，`ProductSearchServiceImpl:145-150`、`ProductHybridSearchServiceImpl:462-489`）。**索引中无覆盖的包含标签按 D-EVAL 改进①降级为软排序/不硬剔除**（`sliceRecheck` 回查同步跳过，`ProductHybridSearchServiceImpl:401,495-507`），避免清空候选池。
  - **排除类 `excludeTasteTags`**：ES 侧固定走 `must_not terms` 查 `mandatoryTasteTags`（`ProductSearchServiceImpl:333-336`），**不参与上述软过滤降级**。`must_not` 查一个全空字段不会返回空集，而是**静默一条都不排除**——即当前「不要辣 / 不要某风味」的排除过滤实际是失效的（漏排除），不是有兜底保护。

### 2.2 当前 `FLAVOR:*` 与 `mandatoryTasteTags` 覆盖为 0 的根因：数据，不是代码

开发库与本机 ES（`menu-products-current`，75 条文档）实测：

- `product_specification_groups` 按 `name` 共 9 类：**辣度(27)/甜度(1)/温度(1)** 命中词表，其余 6 类为加饭(24)、份量(9)、面量(8)、粉量(8)、蘸料(8)、酱汁(8)；
- `蘸料` / `酱汁` 虽在 `FLAVOR_GROUPS` 白名单内，但其下选项为「不加蘸料 / 红油 / 香醋」「原味酱汁 / 酱汁另放 / 额外酱汁」，均不在 18 个 `FLAVOR` 别名表内，故归一化为 `null`；
- 现有 27 个辣度组均为多档可选（不辣/微辣/中辣/特辣等映射到多个标签），`groupTags.size() > 1`，不产生固定口味；ES 聚合实测 `tasteTags` 仅覆盖 `SPICE:NONE/LIGHT/MEDIUM/HOT`（各 27 篇）、`SUGAR:NONE/LOW/REGULAR`（各 1 篇）和 `TEMP:HOT/ROOM`（各 1 篇），`FLAVOR:*` 与 `mandatoryTasteTags` 非空文档数均为 **0**。

这属于**运营补数据或词表扩充决策**，不是建表、也不是 AI 侧开发采集：

1. **店主按词表配置规格组与选项名（前端入口已于本轮补齐）**：后端本有 `GET/PUT /products/admin/products/{productId}/specifications`（`ProductSpecificationController`，PUT 整份替换仅限 `STALL_MANAGER`），但管理端此前未接表单，导致「店主自定义规格」实际无 UI 可用。本轮已在 `E:/oreder_sys_cloud_admin` 的 `WindowCatalogView.vue` 菜品行补上「规格」弹窗（`spec-model.ts` 纯校验模型 + 词表提示 `TASTE_VOCAB_HINT_ROWS`），店主现在可直接按词表建「口味」组并选用词表内选项名；保存走 `ProductSearchOutboxWriter` 异步刷新搜索文档（ES `tasteTags`/`mandatoryTasteTags` 随后自动更新，非同步即时生效）。固定口味要非空，仍需某组全部选项都归一化为同一个标签（例如单一口味/固定辣度组）；
2. 或扩 `TasteTagVocabulary.FLAVOR` 别名覆盖店主现有用语（如红油、香醋、原味酱汁等，需先明确其对应的风味编码，词表当前无「醋/红油」专门编码），改别名需同步递增 `VERSION` 并重建 ES 菜单索引；
3. ~~可选：管理端给规格组/选项加词表提示~~（**本轮已随「规格」弹窗落地**：弹窗内默认展开 4 个维度的组名规则与词表选项参考，减少自由命名未识别）。

> **当前兜底边界**：包含类硬过滤已靠「无索引覆盖降级软排序」兜住空集（见 `AI_EVAL_BASELINE_REPORT_2026-12-25.md` 状态更新 §1，注意报告 §5 仍记录了兜底实验口径与残余 4/25 空集的细节）；但**排除类过滤因 `mandatoryTasteTags` 全空而形同虚设**（不会报错也不会空集，只是不排除任何菜）。补齐固定口味标签或另议排除字段口径，是后续提升项而非阻断项。

---

## 3. 用户忌口：用户侧，方向相反，已有规范落点

### 3.1 画像字段纪律：`avoid_tags` 恒空是刻意设计

`ai_user_profile.avoid_tags`（V20）字段已在，但 `AiUserProfileDO` 与 `AiUserProfileServiceImpl` 明确约定：**用户没有显式忌口事实源时 `avoidTags` 一律留空（`row.setAvoidTags("")`，`AiUserProfileServiceImpl:188`），绝不从「没点过某类菜」猜测忌口**；入模摘要只陈述可观测事实，不含「不爱吃/忌口」等推断词。因此该字段恒空不是 bug，而是防「把购买缺失当偏好」的纪律。

### 3.2 现成的两个用户侧事实源（都不必新建表）

| 事实源 | 位置 | 特点 | 适配场景 |
|---|---|---|---|
| 订单备注 | `orders.remark`（`OrderDO.remark`，顾客下单时填写） | 自由文本、非结构化，可能含「不要香菜」「少油」等，需清洗与实体抽取 | 事后统计、辅助画像，不适合直接做结构化硬过滤 |
| **长期偏好记忆（P2-6，推荐落点）** | `ai_user_memory`（台账，V21）+ 独立向量集合 `ai_user_memory_v1` | 用户显式说「不吃香菜 / 不吃辣」即一条 `EXPLICIT_PREFERENCE`：显式写入 + 确认落库、防投毒、白名单灰度、用户可查可删、统一永久保存（2026-12-25 三次拍板取消 90 天 TTL，V22 已移除过期字段）；**2026-12-25 二次拍板已与清空历史解耦**，仅用户主动删除/清空与账号注销清理 L3；禁止 `MODEL_INFERRED` 落库 | **用户显式忌口偏好的规范落点**（当前仅注入 AI 助手对话，不影响搜索过滤，见下方约束） |

一条「不吃香菜」由用户主动表达并确认后，进 `ai_user_memory` 是结构化、可控、可撤回的；比从订单备注里猜、或从商品规格里反推更准确，也更符合合规口径。

**把 `ai_user_memory` 当长期忌口事实源时，必须同时知道以下三条运行期事实（2026-12-25 复核补充）**：

1. **作用范围：当前只注入 AI 助手对话，不影响搜索过滤**。L3 召回由 `AiChatServiceImpl:315`（`userMemoryService.recall(userId, guardedInput)` 拼入长期记忆上下文块，失败静默降级）消费；`search-service` 搜索与混合检索**完全不读取 `ai_user_memory`**。因此用户写下「不吃辣」后，AI 助手推荐时会参考，但搜索列表不会因此自动排除含辣菜品。
2. **清空对话历史已与长期偏好解耦（2026-12-25 二次拍板并改代码）**。`AiChatHistoryServiceImpl` 已移除 `AiUserMemoryService` 依赖与 `clearAll` 调用：`DELETE /api/ai/chat/history` 只清 Spring AI 会话、`ai_message_outbox` 与通知侧展示消息，**保留 L3 长期偏好**。L3 删除只走两条路径：偏好管理页单删/清空全部、账号注销强制清理（2026-12-25 三次拍板取消 90 天到期自动清理，偏好统一永久保存，V22 已移除 `expires_at`；`AccountDeletionAiCleanupService` 链路不变）。代码与 `AiChatHistoryServiceImplTest` 已更新，本地 `.local/verify_p26_memory.py` 第 8 节断言也已改为「清历史后 L3 保留、再走 `/ai/memory` 清空」；已完成重打包重启 `ai-service` 并经网关实测生效（56/56 通过）。
3. **学生端偏好管理页已落地**。`AiUserMemoryController`（`/ai/memory`，全部 `CUSTOMER`）提供 `GET/POST /ai/memory`、`POST /ai/memory/confirm`、`DELETE /ai/memory/{id}`、`DELETE /ai/memory`。学生端新增 `api/ai-memory.uts` 与 `pages/assistant/memory.uvue`（已注册 `pages.json`），助手对话页右上角新增「偏好」入口；列表、新增、单删、清空全部均已接入，并对 `AI_503_11`（L3 关闭或账号未命中灰度白名单）做了未开放提示降级（列表/删除仍可用）。清空对话弹窗文案同步为「已保存的偏好不受影响」。「对话中模型提议→用户确认」的话术串联尚未做，当前通过偏好页显式添加即可生效。
4. **本机灰度配置提醒**：L3 默认 `enabled=false` 且白名单为空（此前 54/54 是用 `.local/start_e2e_stack.py` 临时注入环境变量测的）。本轮已在本地私有 `.env` 补 `AI_MEMORY_LONG_TERM_ENABLED=true` 与 `AI_MEMORY_LONG_TERM_ALLOWED_USER_IDS=11,20,24`（smoke 学生 11 与测试号 20/24），并在 `.env.example` 补充注释示例；重启 `ai-service` 后白名单内账号即可正常写入和召回。

### 3.3 什么时候才需要新建表

只有要升级到「**结构化忌口 → 搜索硬过滤，自动排除含某食材的菜**」时，才需要两件事：

1. **商品侧「食材 / 过敏原」维度标签**（当前 `TasteTagVocabulary` 只有 SPICE/SUGAR/TEMP/FLAVOR，无 `INGREDIENT` 维度）——需要店主为每道菜维护食材/过敏原，并新增受控维度与 ES 字段（香菜、花生、海鲜等食材维度与现有 `FLAVOR` 风味维度不同，不能简单把「香菜」塞进风味别名了事）；
2. 用户侧结构化忌口（如 `ai_user_memory` 中白名单化的结构化忌口项）与食材维度做匹配排除，且该链路要明确是否及如何参与搜索过滤。

> **真正的缺口在商品侧食材/过敏原标签，不在用户忌口表。** 用户忌口侧已有 P2-6 长期记忆作为规范落点，无需新建表；是否做「忌口硬过滤」取决于商品侧是否愿意维护食材维度，属后续产品决策。

---

## 4. 落地建议与待决

| 事项 | 归属 | 建议 | 状态 |
|---|---|---|---|
| 补齐 `FLAVOR:*` / `mandatoryTasteTags` 覆盖 | 店主 / 运营 / 产品 | 按词表配规格组与选项（固定口味需组内全部选项归一为同一标签），或扩 `TasteTagVocabulary.FLAVOR` 别名（递增 `VERSION` + 重建索引） | 运营补数据，非阻断；未补前排除过滤形同虚设 |
| 管理端规格词表提示 | 管理端前端 | 在「规格」弹窗展示受控组名规则与选项别名 | **已完成**（随规格弹窗上线，未重启/部署前端服务） |
| 用户显式忌口记录（对话/助手侧生效） | 用户侧 / 学生端 | 复用 `ai_user_memory` 的 `EXPLICIT_PREFERENCE`；学生端偏好管理页已接好（`pages/assistant/memory`），清历史已解耦保留 L3 | 后端已重打包重启并经网关 56/56 实测通过，学生端本地 harness 测试通过；HBuilderX 真机编译联调与对话内自动提议话术后续再做 |
| 结构化忌口硬过滤（搜索侧生效） | 商品侧 + 用户侧 + 搜索侧 | 需先新增商品「食材/过敏原」维度标签与受控词表，并拍板 L3 忌口是否参与搜索排除，再谈排除过滤 | 待产品决策 |

---

## 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-25 | 初稿：梳理商品口味（店主侧 V12 规格 → `TasteTagVocabulary` → ES `tasteTags`/`mandatoryTasteTags` → 搜索过滤）与用户忌口（`ai_user_profile.avoid_tags` 恒空纪律、`orders.remark`、P2-6 `ai_user_memory`）两条数据链路，明确方向相反、当前均不需新建表，真正缺口在商品侧食材/过敏原维度。 |
| 2026-12-25 | 复核修订（对照源码与本机 ES/MySQL 实测）：① 区分软过滤降级只作用于包含类 `tasteTags`、排除类 `excludeTasteTags` 走 `must_not` 查空的 `mandatoryTasteTags` 导致静默漏排除；② 补 `normalize` 组名子串匹配与白名单差异；③ 补规格组 `name` 列名与 9 类实测数量、ES 标签分布；④ 补 L3 仅注入助手对话不影响搜索、`clearHistory` 连带 `clearAll` 清空 L3 的产品张力、`/ai/memory` 与 `/ai/memory/confirm` 后端接口已就绪的事实。未改代码。 |
| 2026-12-25 | 落地执行（用户按建议拍板）：① 清历史与 L3 解耦——`AiChatHistoryServiceImpl` 移除 `userMemoryService.clearAll`，只清对话保留长期偏好，单测与文档同步；② 学生端新增 `api/ai-memory.uts`、`pages/assistant/memory.uvue` 与助手页「偏好」入口、清空文案提示，harness 测试通过；③ 补齐管理端缺失的规格编辑链路——`catalog.ts` 规格 API、`WindowCatalogView.vue`「规格」弹窗与 `spec-model.ts` 词表提示/校验，管理端 103 项测试与类型检查通过；④ 本地 `.env` 开启 L3 灰度白名单 `11,20,24` 并补 `.env.example`。 |
| 2026-12-25 | 运行期验证：经用户授权执行 Maven（相关 36 项单测通过、`ai-service` 打包 `BUILD SUCCESS`），停旧进程并重启 `ai-service`（新 PID 35580，加载新 L3 灰度配置并注册 Nacos）；真实网关 `verify_p26_memory.py` 56/56 通过（清历史后 L3 台账与 Milvus 向量保留、`/ai/memory` 单独清空归零、账号注销强制清理 L3），`verify_tail.py`（V18 场景参数、角色 403、`ai.*` 指标）复测全部通过。 |
