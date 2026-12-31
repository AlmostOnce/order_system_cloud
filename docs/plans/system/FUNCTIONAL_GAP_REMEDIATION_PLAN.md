# 全系统功能缺口补齐实施计划

- 文档日期：2026-12-30
- 当前状态：**批次一、批次二已完成并通过运行期验收；批次三 G7、G8、G10、G11 代码与文档已完成**（2026-12-30 已确认 D1–D7；D6 选方案 A；D3 为「经理只管评论类业务内容，头像/昵称/图片封禁仍归系统管理员」；复核修正 G9：S1 语义混合检索已接入，仅遗留独立接口并入 G10 清理。2026-12-30 运行期验收 RT-1~RT-7、RT-9 全部通过（94/94）；批次三的 RT-8 运行期项待执行，其余已完成）
- 审查范围：后端 `order_system_cloud`、管理端 `E:/oreder_sys_cloud_admin`、学生端 `E:/order_system_cloud_user`
- 关联文档：
  - 跨模块遗留台账：`docs/project/tasks/PENDING_TASKS.md`
  - 学生端联调主线：`docs/project/roadmap/NEXT_STEPS.md`
  - 管理端统计扩展：`docs/plans/statistics/ADMIN_STATISTICS_EXPANSION_PLAN.md`
  - 评价服务现状与设计：`docs/services/comment/COMMENT_SERVICE.md`、`comment-service/README.md`
  - 库存服务边界：`stock-service/README.md`
  - 语义检索计划：`docs/plans/search/S1_SEMANTIC_HYBRID_SEARCH_PLAN.md`
  - AI 记忆设计：`docs/plans/ai/AI_MEMORY_PLAN.md`
  - 售后工单设计：`docs/plans/support/SUPPORT_FEEDBACK_PLAN.md`

---

## 1. 背景与审查结论

2026-12-30 对三端做了一次功能缺口审查：解析后端 15 个业务服务的 284 个对外接口，与管理端、学生端的调用点做匹配；核对管理端 30 个路由、24 个菜单项的角色权限，学生端 `pages.json` 的 38 个页面与 API 引用；逐条核对各服务 README 的「已知限制」；对可疑项逐个读代码确认。

结论：

- **学生端主链路完整**：浏览、搜索/推荐、购物车、下单支付、取餐码、退款/申诉、评价与讨论、收藏与榜单、优惠券、余额、消息、AI 助手、工单、账号安全都有页面与接口，未发现断链；登录与会话恢复已严格限定 `CUSTOMER`，调试用管理页已清除。
- **管理端运营能力基本齐全**：目录维护（餐厅/档口/分类/菜品/规格/图片）、订单工作台、取餐核销、退款审批、工单、优惠券、账号治理、内容治理、审计、报表、AI 配置均有页面。
- **明显缺口集中在两处**：
  1. 管理端运营闭环缺三块——**库存/售罄无管理入口**、**菜品评价无管理端页面**、**举报处置不落到内容**；支付域只有 CUSTOMER 接口，管理端完全查不到支付单。
  2. 少量**后端已实现但前端未接入**的接口（AI 记忆确认、知识库详情/检索测试、工单索引回填），以及若干遗留/兼容接口需要收口。

审查局限：以上为源码与路由的静态核对，未启动服务、未运行 Maven；审查脚本位于本地 `.local/audit/`（不入库，可删）。各缺口落地后仍需按项目约定做运行期验证。

角色称呼对照（`docs/database/DATA_DICTIONARY.md`）：`STALL_MANAGER` 店主、`RESTAURANT_MANAGER` 食堂经理、`GENERAL_MANAGER` 总经理、`SYSTEM_ADMIN` 系统管理员、`CUSTOMER` 学生。

---

## 2. 缺口总表

| 编号 | 缺口 | 涉及端 / 服务 | 优先级 | 主要证据 | 批次 |
|---|---|---|---|---|---|
| G1 | 库存 / 售罄没有任何管理入口 | stock-service、product-service、管理端 | P1 | `stock-service` 仅 `/internal/stocks/**`；`stock_flow.biz_type` 已预留 `ADMIN_ADJUST` 但无接口（`stock-service/README.md` 第 219 行自认）；管理端无库存字段与页面；库存只能由 `tools/seed-local-development-data.py` 写入 | 批次一 |
| G2 | 菜品评价没有管理端页面；评价改删角色口径需调整 | comment-service、管理端 | P1 | 管理端 `src/api/reviews.ts` 只调用 `/comments/window-reviews/**` 与 `/comments/discussions/{id}/hide`；`COMMENT_SERVICE.md` 第 6 行写明「暂不含……审核后台及前端入口」；窗口评价删除 2026-12-05 起把总经理排除（`WindowReviewController` 注释与 `ReviewAuthorityServiceImpl.hasAnyManagerRole`） | 批次一 |
| G3 | 举报受理的处置不落到内容；经理侧只能处理评论类业务内容 | user-service、comment-service、管理端 | P1 | `PATCH /moderation/reports/status` 只改状态；`ReportQueueView.vue` 无隐藏动作且仅 `SYSTEM_ADMIN` 可见；头像/昵称重置与图片黑名单接口、页面均限定 `SYSTEM_ADMIN`（D3 修订后保持不变）；菜品评价讨论无管理端页面 | 批次一（依赖 G2） |
| G4 | 支付域没有管理端 | payment-service、管理端 | P2 | `PaymentController` 三个接口均 `hasRole('CUSTOMER')`；管理端无 `payments` API 模块；`payment-service/README.md` 已知限制 | 批次二 |
| G5 | 经营指标缺跨域部分 | comment / coupon / stock / order、管理端统计 | P2 | `ADMIN_STATISTICS_EXPANSION_PLAN.md` 未勾选项：各服务新增管理端汇总接口（独立排期） | 后续另做详细计划 |
| G6 | AI 记忆「对话确认」链路未接 | ai-service、学生端 | P2 | `POST /ai/memory/confirm` 已实现（写 `BUSINESS_CONFIRMED`），两端前端均无调用；`pages/assistant/chat.uvue` 只调 `/ai/chat/stream` 与偏好页手动 `/ai/memory` | 批次二（D6 已定：方案 A） |
| G7 | 知识库缺文档详情与检索测试 | ai-service、管理端 | P3 | 管理端 `fetchKnowledgeDocument`（`GET /ai/admin/knowledge/documents/{id}`）与 `/ai/knowledge/search` 无调用；`KnowledgeBaseView.vue` 只有列表与本地关键词过滤 | 批次三 |
| G8 | 工单向量索引回填无管理入口 | support-service、管理端 | P3 | `POST /support/management/tickets/ai-index/backfill` 已实现并带审计，管理端 `backfillTicketIndex` 已封装但无页面调用 | 批次三 |
| G9 | 语义搜索（已核实，非缺口） | search-service、学生端 | — | S1 已通过 `/search/products` 的 `naturalQuery` 接入（`search.hybrid.enabled` 默认 `true`），详见 §3 G9；仅遗留独立接口并入 G10 清理 | 已核实 |
| G10 | 遗留 / 兼容接口收口 | product / payment / order / search-service | P3 | `/products/{productId}/rating` 与 `/comments/products/{id}/rating` 功能重复且无调用方；`/payments/{paymentId}` 无前端调用；`/orders/rankings/sales` 为旧兼容路径；`/auth/account-activation/verify` 为历史验证码兼容；`/search/products/semantic` 已被 `/search/products` 混合检索取代、无前端调用 | 批次三 |
| G11 | 文档与代码不一致 | 文档 | P3 | `comment-service/README.md` 首段「无删除功能，无商家回复功能」与软删除、讨论/官方回复不符；管理端 `README.md`「暂缓能力」仍称订单队列缺失 | 随各批次 |

### 2.1 进度速览（2026-12-30 按代码与开发库核对）

| 编号 | 当前进度 | 关键证据 | 剩余工作 |
|---|---|---|---|
| G1 | 已实现并通过运行期验收 | stock-service 管理调整内部接口、product-service `ProductStockAdministrationController`、管理端 `catalog.ts` + `pages/windows/stock-model.ts` + `WindowCatalogView.vue` | 已完成 RT-1、RT-2（幂等、并发、越权 403、范围收敛） |
| G2 | 已实现并通过运行期验收 | comment-service 角色表达式调整与 `GET /comments/admin/products`、管理端 `reviews.ts` + `ReviewsView.vue` | 已完成 RT-3（越权 403、范围收敛、软删与评分汇总同步） |
| G3 | 已实现并通过运行期验收 | 迁移 `V21__add_content_report_source_scope.sql` 已在开发库执行并核验；comment-service 内部接口 `/internal/comments/discussions/{discussionId}/source` 与 `/hide`；user-service 来源固化、角色收敛与处置动作；管理端处置动作与三角色权限 | 已完成 RT-4、RT-5、RT-9（来源固化、三角色范围、隐藏生效、失败回滚、审计来源可查） |
| G4 | 已实现并通过运行期验收 | payment-service `PaymentAdministrationController` 的 `GET /payments/admin/orders/{orderId}`、管理端 `payments.ts` 与只读支付单对话框、订单工作台与退款审批页入口 | 已完成 RT-6（角色边界、字段一致、订单不存在 404、写方法 405） |
| G5 | 仅登记 | D5 已定后续另做详细计划 | 指标清单与口径 |
| G6 | 已实现并通过运行期验收 | ai-service `AiChatResponse` 新增 `memoryProposal` 分量与 `AiMemoryProposalServiceImpl`（偏好表达闸门 + 结构化判定 + 敏感复核 + 同会话一条）；学生端 `confirmAiMemory` 与对话页「记住 / 忽略」提议条 | 已完成 RT-7（提议、确认写入 BUSINESS_CONFIRMED、忽略不写库、敏感不提议、同会话一条）；学生端脚本测试通过 |
| G7 | 已实现（待运行期验收） | 管理端 `knowledge-tools.ts` + `KnowledgeBaseView.vue` 详情抽屉与检索测试，`ai-knowledge.ts` 扩 `fetchKnowledgeDocument`/`searchKnowledge`；单测 `knowledge-tools.test.ts` | 运行期项 RT-8（打开详情抽屉、执行检索测试） |
| G8 | 已实现（待运行期验收） | 管理端 `ticket-backfill.ts` + `TicketsView.vue` 补齐向量索引入口（单批、游标、二次确认），`tickets.ts` 扩 `backfillTicketIndex`；单测 `ticket-backfill.test.ts` | 运行期项 RT-8（跑一批工单索引回填） |
| G9 | 已核实非缺口 | S1 已通过 `/search/products` 的 `naturalQuery` 接入 | 独立接口已随 G10 下线 |
| G10 | 已完成 | 删除 `/products/{productId}/rating`、`/payments/{paymentId}`、`/search/products/semantic`；`/orders/rankings/sales`、`/auth/account-activation/verify` 保留并标注 | 全仓检索确认无引用，保留项文档有说明 |
| G11 | 已完成 | `comment-service/README.md`、管理端 `README.md`、`API_DOCS.md`、`product-service/README.md` 等已按现状改写 | 逐份改写并核对 `PENDING_TASKS.md` A4 |

> 核对方式与限度：进度由静态代码阅读、开发库 `information_schema` 查询与 2026-12-30 运行期验收共同得出。批次一、二的运行期项已按 §7.2 执行并全部通过；批次三 G7、G8、G10、G11 的代码与文档已完成，其运行期项 RT-8 未执行。

---

## 3. 分项设计

### G1 库存 / 售罄管理（P1）

**现状核实**

- `stock-service` 只有 `StockInternalController`（`/internal/stocks`：`/windows/{windowId}`、`/{windowId}/{productId}`、`/deduct`、`/restore`、`/recommendations/batch`）与 `StockRefundInternalController`（`/refund`），没有调整接口；`StockService` 也无调整方法。
- `stock_flow.biz_type` 注释与常量 `StockFlowTypes.ADMIN_ADJUST` 已预留「管理员手工调整」，`stock_flow` 表含 `operator_id`、`remark`、`before_qty`、`after_qty`，数据模型就是为管理调整准备的。
- `product-service` 已有 `ProductStockController`（`GET /products/windows/{windowId}/stocks`，`CUSTOMER`）经 `StockServiceClient` 读取库存；管理端 `ProductAdministrationController` 的 DTO 不含库存字段，管理端无任何库存展示或编辑。
- 库存记录只由 `tools/seed-local-development-data.py` 写入；未配置库存的菜品 `ProductStockVO.configured=false`。

**已确认口径（D1，2026-12-30）**：**只允许店主（`STALL_MANAGER`）设置库存**，按窗口范围校验；食堂经理、总经理、系统管理员不开放库存调整。

**目标**

店主可在管理端为自己档口的菜品设置库存与售罄状态，调整留流水可追溯；学生端现有库存展示与下单扣减逻辑不变。

**方案**

1. **stock-service 增加管理调整内部接口**
   - 建议契约：`PUT /internal/stocks/admin/windows/{windowId}/products/{productId}`，请求体 `{ "mode": "SET" | "DELTA", "quantity": 20, "reason": "午市补货", "requestId": "<幂等键>", "operatorId": 123 }`，返回调整后的 `StockVO`。
   - 事务内 `SELECT ... FOR UPDATE` 锁库存行（不存在时按 D1 默认允许首次设置，初始化 `total_qty` 与 `available_qty`），校验结果不小于 0，写 `stock_flow`（`biz_type=ADMIN_ADJUST`，`biz_ref=requestId`，`operator_id` 取请求传入值，`remark=reason`），`version` 自增，提交后发布 `stock-changed-v1` 使缓存失效。
   - 幂等：同一 `requestId` 重复提交返回首次结果，不重复写流水（复用 `uk_biz_flow`）。
2. **stock-api 增加管理客户端**：新增 `StockAdminClient`（Feign + 内部令牌），供 `product-service` 调用；不改动既有 `StockServiceClient`。
3. **product-service 暴露管理端接口**
   - 新增 `PUT /products/admin/windows/{windowId}/products/{productId}/stock`，`@PreAuthorize("hasRole('STALL_MANAGER')")`，用 `DefaultDataScopeService.checkWindowAccess(userId, windowId)` 校验窗口范围，校验菜品属于该窗口，透传操作者 ID，加 `@Audited(action = "STOCK_ADJUST", targetType = "PRODUCT", ...)`。
   - 同时提供 `GET /products/admin/windows/{windowId}/stocks`（`hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')` 只读，按窗口范围校验）供管理端列表展示；写接口仍仅店主。
4. **管理端**：`WindowCatalogView.vue` 菜品行增加「库存」列与「调整库存」按钮；按钮仅 `STALL_MANAGER` 可见（`RESTAURANT_MANAGER` 只读展示或不展示，按实现取舍），弹窗支持设为指定可售数、售罄（0）、补货，二次确认，提交期间禁用，失败展示服务端原文。
5. **学生端**：不改动。`menu.uvue` 已消费 `/products/windows/{windowId}/stocks`，调整后随刷新生效。

**默认决策（如有异议再调整）**：支持「设为指定可售数」与「增减」两种语义；允许未配置库存的菜品首次设置；库存为 0 不自动改菜品上下架状态（售罄由学生端库存展示表达）。

**验收标准**

- [ ] 店主在自己档口设置库存后，学生端该菜品库存数/售罄状态在下次刷新立即反映；跨窗口请求被拒。
- [ ] 食堂经理、总经理、系统管理员调用调整接口被拒绝（403）；学生端只读接口契约不变。
- [ ] 调整生成 `ADMIN_ADJUST` 流水，含操作者、调整前后数量、备注；同一 `requestId` 重复提交不产生第二条流水。
- [ ] 调整后下单扣减、取消回补、退款回补行为与现状一致；并发调整与下单不出现负库存。

**实施结果回填（2026-12-30 按代码核对）**

- `stock-api`：新增 `StockAdminClient`（Feign + `fallback` 降级工厂）、`StockAdminAdjustRequest`、`StockAdjustMode`（`SET` / `DELTA`）。
- `stock-service`：`StockInternalController` 新增 `PUT /internal/stocks/admin/windows/{windowId}/products/{productId}`；`StockServiceImpl` 实现管理调整——事务内 `SELECT ... FOR UPDATE` 锁库存行，幂等预检命中既有 `ADMIN_ADJUST` 流水时直接返回首次调整结果，否则写 `ADMIN_ADJUST` 流水（`biz_ref` = 管理端 `requestId`），并按 `version` 乐观更新自增；`StockFlowMapper` 明确幂等由唯一键 `(biz_type, biz_ref, stock_id)` 保证；新增 `StockAdminAdjustTest`。
- `product-service`：新增 `ProductStockAdministrationController`（`GET /products/admin/windows/{windowId}/stocks` 只读、`PUT /products/admin/windows/{windowId}/products/{productId}/stock` 调整）、`ProductStockAdminService` / `ProductStockAdminServiceImpl`、`ProductAdminStockVO`、`ProductStockAdjustRequest`；新增 `ProductStockAdministrationControllerTest`、`ProductStockAdminServiceTest`。
- 管理端：`src/api/catalog.ts` 新增 `listWindowStocks`、`adjustProductStock` 及 `ProductAdminStock` / `StockAdjustMode` / `ProductStockAdjustRequest` 类型；`src/pages/windows/stock-model.ts` 提供 `parseStockQuantity`、`buildStockPreview`、`buildStockAdjustRequest`、`createStockRequestId`、`applyStockPreset`、`describeStock`（数量解析、调整预览、请求体构造、幂等键生成、售罄与补货预设、展示文案）；`WindowCatalogView.vue` 增加库存列、调整按钮（`canAdjustStock` 控制，仅店主可写）与调整弹窗（调整方式、数量、原因，提交期间锁定输入）；新增 `src/pages/windows/__tests__/stock-model.test.ts`。
- 验证状态：静态代码核对 + 用例已编写；本轮未运行 Maven 与管理端测试脚本，运行期行为（并发调整不产生负库存、下单扣减与取消/退款回补一致）待授权后实测。

**不包含**：库存流水查询页、库存告警、多规格组合库存（`product-service/README.md` 已列限制）。

---

### G2 菜品评价管理端页面与评价改删角色调整（P1）

**现状核实**

- 学生端「评价」分为菜品评价（`/comments/products/{productId}`、`/comments/me`）与窗口评价（`/comments/window-reviews/**`），带图片、标签、讨论（`ReviewDiscussionController`）。
- 现有角色口径：
  - 菜品评价 `PUT/DELETE /comments/{commentId}`：`CUSTOMER`（作者本人）、`STALL_MANAGER`、`RESTAURANT_MANAGER`、`GENERAL_MANAGER`；服务层 `ReviewAuthorityServiceImpl.requireManageable` 再按 `hasAnyManagerRole`（仅 `RESTAURANT_MANAGER`、`STALL_MANAGER`）与 `coversWindow` 判定。
  - 窗口评价 `PUT/DELETE /comments/window-reviews/{reviewId}`：`CUSTOMER`、`STALL_MANAGER`、`RESTAURANT_MANAGER`；注释写明「总经理与系统管理员不在角色表达式中」。
  - 讨论回复/隐藏：`STALL_MANAGER`、`RESTAURANT_MANAGER`、`GENERAL_MANAGER` 均可回复与隐藏（`hide` 不含 `SYSTEM_ADMIN`）。
- 管理端 `ReviewsView.vue` 只做窗口评价与讨论回复/隐藏，全仓无 `/comments/products` 调用；comment-service 也没有「按管理范围列出菜品评价」的接口。

**已确认口径（D2，2026-12-30）**

- 评价的修改/删除（窗口评价与菜品评价）**只由总经理（全平台）与食堂经理（本餐厅范围）管理**；**收回店主权限**（店主不能对自己店里或任何评价做改删）。
- 窗口评价删除需把总经理加回后端角色表达式与范围判定。
- 店主保留对评价的官方回复与隐藏讨论（商家客服能力）；如也要收回，另行确认。

**目标**

- 总经理、食堂经理可在管理端按范围查看、回复、隐藏讨论、删除菜品评价；窗口评价删除同口径开放。
- 店主不再出现在评价改删的角色表达式中，直接调接口 403。

**方案**

1. **comment-service 角色与权限改造**
   - `WindowReviewController` 的 `PUT/DELETE /comments/window-reviews/{reviewId}` 角色表达式改为 `hasAnyRole('CUSTOMER','RESTAURANT_MANAGER','GENERAL_MANAGER')`，`@Audited` 的 `roles` 同步为 `{"RESTAURANT_MANAGER","GENERAL_MANAGER"}`；更新类注释（删除 2026-12-05「总经理退出」说明）。
   - `CommentController` 的 `PUT/DELETE /comments/{commentId}` 角色表达式改为 `hasAnyRole('CUSTOMER','RESTAURANT_MANAGER','GENERAL_MANAGER')`，`@Audited` 的 `roles` 同步移除 `STALL_MANAGER`。
   - `ReviewAuthorityServiceImpl.hasAnyManagerRole` 改为只认 `RESTAURANT_MANAGER` 与 `GENERAL_MANAGER`；`coversWindow` 已按范围快照支持平台范围（总经理）与餐厅范围（食堂经理），无需改逻辑，但需补测试覆盖总经理与店主被拒。
   - 讨论回复/隐藏的角色表达式保持不变（`STALL_MANAGER` 仍可回复/隐藏）。
2. **comment-service 新增管理端菜品评价列表接口**
   - 建议契约：`GET /comments/admin/products?windowId=&cursor=&limit=&score=&hasImages=`，`hasAnyRole('RESTAURANT_MANAGER','GENERAL_MANAGER')`。
   - 范围收敛：传入 `windowId` 时先做窗口范围校验；不传时按操作者可见窗口集合过滤（复用 `ReviewAuthorityServiceImpl.coversWindow` 及其 `CommentScopeClient` / `CommentWindowClient` 范围快照，与现有改删鉴权同源），不允许跨范围返回。
   - 返回结构对齐窗口评价管理视图：评价 ID、菜品 ID 与名称、窗口 ID 与名称、作者名/头像、评分、正文、图片、标签、时间、讨论数；分页沿用游标协议。
3. **管理端**
   - `src/api/reviews.ts` 增加 `listProductComments`、`deleteProductComment`、`deleteWindowReview`（及必要的类型）；`src/admin/permissions.ts` 保持评价管理页对三种业务角色开放（店主仍需回复/隐藏讨论），删除按钮与「菜品评价」页签按角色控制：仅 `RESTAURANT_MANAGER`、`GENERAL_MANAGER` 可见。
   - `ReviewsView.vue` 增加「菜品评价 / 窗口评价」切换：菜品评价按窗口选择（复用现有档口下拉与范围）后加载列表；评价卡片复用现有讨论抽屉、回复框、隐藏按钮；新增删除评价按钮（危险样式 + 二次确认 + 结果反馈）。
4. **文档同步**：更新 `comment-service/README.md` 首段与已知限制、`docs/services/comment/COMMENT_SERVICE.md`（角色矩阵与审核后台现状）、`docs/architecture/api/API_DOCS.md`、管理端 `DESIGN.md` / `UX-CONTRACT.md`、`PENDING_TASKS.md` B1 备注。

**验收标准**

- [ ] 食堂经理只看到本餐厅档口评价，总经理看到全平台；跨范围查询与写操作被拒。
- [ ] 店主调用评价改删接口返回 403；管理端评价页对店主不显示删除按钮与菜品评价页签，回复/隐藏仍可用。
- [ ] 总经理、食堂经理可删除窗口评价与菜品评价，删除后学生端列表、评分、汇总同步消失（评分事件按既有链路更新）。
- [ ] 写操作均落审计（操作者、对象、结果）；系统管理员无入口且直接调接口被拒。
- [ ] 管理端单测与类型检查通过；后端静态编译通过，运行期联调另记。

**实施结果回填（2026-12-30 按代码核对）**

- 角色表达式已改：`WindowReviewController`、`CommentController` 的 `PUT` / `DELETE` 统一为 `hasAnyRole('CUSTOMER','RESTAURANT_MANAGER','GENERAL_MANAGER')`（总经理加回、店主移出）；`ReviewAuthorityServiceImpl.hasAnyManagerRole` 只认 `RESTAURANT_MANAGER` 与 `GENERAL_MANAGER`；讨论回复与隐藏的角色表达式未动，店主仍可回复与隐藏。
- 新增管理端菜品评价列表：`CommentController` 的 `GET /comments/admin/products`，角色 `hasAnyRole('RESTAURANT_MANAGER','GENERAL_MANAGER')`，范围按 `ReviewAuthorityServiceImpl.coversWindow` 收敛，配套 `AdminProductCommentVO`、`AdminProductCommentPageVO` 与 `AdminProductCommentPageTest`。
- 管理端：`src/api/reviews.ts` 新增 `listProductComments`、`deleteProductComment`、`deleteWindowReview`；`ReviewsView.vue` 增加「菜品评价 / 窗口评价」切换、菜品评价列表加载与删除按钮（删除按钮仅总经理、食堂经理可见，店主保留回复与隐藏讨论）；`src/api/__tests__/reviews.test.ts` 覆盖三个新接口。
- 验证状态：静态代码核对 + 用例已编写；本轮未运行 Maven 与管理端测试脚本，运行期的越权 403 与范围收敛行为待实测。

**不包含**：追评、评分分布直方图、批量处置、评价恢复（撤销删除）。

---

### G3 举报受理与违规处置闭环（P1，依赖 G2）

**现状核实**

- 学生端举报对象为 `COMMENT`（讨论/回复的 `discussionId`）、`AVATAR`、`NICKNAME`（`ReportTargetType`）；`ContentReportServiceImpl` 落 `content_report` 表并给每个启用的系统管理员发站内信；头像/昵称举报靠 `sourceDiscussionId` 反查作者，但**不落库来源讨论/窗口/餐厅**。
- 管理端 `ReportQueueView.vue` 只有「去处置 / 已处置 / 驳回」，后端 `PATCH /moderation/reports/status` 仅改状态，不触碰被举报内容。
- 已有但只在系统管理员侧开放的处置能力：
  - 头像重置 `POST /users/{uuid}/avatar/reset`（封内容 + 删文件 + 清列 + 处罚升级制，`UserModerationAdministrationController` 类级 `hasRole('SYSTEM_ADMIN')`）。
  - 昵称重置 `POST /users/{uuid}/nickname/reset`（固定名 + 黑名单 + 踢下线 + 升级制，同上）。
  - 图片封禁/解封 `/files/admin/blacklist/**`（`FileBlacklistAdminController` 类级 `hasRole('SYSTEM_ADMIN')`，按图片地址、文件键或内容摘要全局封禁）。
  - 举报受理 `/moderation/reports/**`（`ContentReportAdministrationController` 类级 `hasRole('SYSTEM_ADMIN')`）。
  - 评论隐藏 `POST /comments/discussions/{id}/hide`（不含系统管理员，也不含菜品评价讨论的管理端入口）。

**当前进度（2026-12-30 按代码与开发库核对）**

- 已完成：
  - 迁移脚本 `docs/database/migrations/user_db/V21__add_content_report_source_scope.sql` 已就绪，并在开发库执行完毕——`content_report` 已有 `source_window_id`、`source_restaurant_id` 两列（`BIGINT UNSIGNED NULL`），组合索引 `idx_content_report_source_restaurant (source_restaurant_id, target_type, status)` 已建立；两列注释经 `information_schema.columns` 的 `HEX(column_comment)` 核验为正常 UTF-8 字节（`E4B8BE` / `E8AEA8` 开头），无双重编码。脚本尚未纳入版本管理。
  - comment-service 内部接口已实现：`CommentModerationInternalController` 提供 `GET /internal/comments/discussions/{discussionId}/source`（反查讨论所属评价的档口与餐厅）与 `POST /internal/comments/discussions/{discussionId}/hide`（按举报来源隐藏讨论，携带操作者与来源标注）；配套 `ReviewDiscussionReportHideTest`。
- 本轮补齐（G3-3 ~ G3-6 已完成）：
  - user-service：`ContentReportDO` 增 `sourceWindowId` / `sourceRestaurantId`；提交 `COMMENT` 举报时经 `CommentSourceClient` 反查来源并写入归属（反查失败留空、不阻断举报）；`ContentReportMapper` 的聚合与概览加受理方类型限制与范围限制；`ContentReportServiceImpl` 三个方法改带 `ReportOperatorScope`，受理时按角色 + 数据范围收敛并执行处置动作。
  - `ContentReportAdministrationController` 类级放开为 `hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER','RESTAURANT_MANAGER')`；`PATCH /moderation/reports/status` 增加可选 `action`（`HIDE_COMMENT` / `RESET_AVATAR` / `RESET_NICKNAME`），按举报类型与角色校验，动作先执行成功后才改状态，失败整体回滚。
  - 管理端：`permissions.ts` 的 `REPORT_QUEUE_ALLOWED_ROLES` 放开为 3 角色（`IMAGE_BLACKLIST_ALLOWED_ROLES` 未动）；新增 `pages/moderation/report-actions.ts` 判定「哪个角色对哪类对象能执行哪个动作」；`ReportQueueView.vue` 渲染隐藏评论 / 重置头像 / 重置昵称，「去处置」仍仅系统管理员可见。
  - 头像 / 昵称重置与图片黑名单保持 `SYSTEM_ADMIN` 不变，已在代码层复核（`UserModerationAdministrationController`、`FileBlacklistAdminController` 的类级注解未动），与 D3 修订口径一致。
- 验证：后端 javac 离线编译 11 个源文件通过，新增 `ContentReportServiceImplTest` 11 例全绿（离线 JUnit Platform Launcher，未运行 Maven）；管理端 `npm run type-check` 通过、举报相关 2 个测试文件 8 例全绿。运行期联调（真实账号、越权 403 实测）待授权后执行。
- 文档同步（G3-6）：`API_DOCS.md` 新增「举报受理与违规处置」章节（含角色与范围矩阵）；`user-service/README.md`、`comment-service/README.md` 补类职责、迁移说明与内部接口章节；`PENDING_TASKS.md` B4/B5/B6 补 2026-12-30 决策备注；管理端 `ADMIN_ROLE_SYSTEM_ADMIN.md`、`ADMIN_ROLE_GENERAL_MANAGER.md`、`ADMIN_ROLE_STALL_MANAGER.md`、`ADMIN_ROLE_PAGE_PLAN.md` 同步角色口径。

**已确认口径（D3，2026-12-30 修订）**

- **职责划分**：**经理（总经理、食堂经理）只管理评论/评价这类业务内容**（隐藏评论、删除评价）；**头像、昵称仍由系统管理员管理**（重置头像、重置昵称接口与账号治理页保持 `SYSTEM_ADMIN` 不变）；图片黑名单（内容级封禁/解封）也保持系统管理员现有能力，不向经理开放。
- **举报受理分工**：
  - 系统管理员：全部类型（`COMMENT` / `AVATAR` / `NICKNAME`）举报；既有重置头像、重置昵称、图片封禁能力不变；新增对 `COMMENT` 举报执行隐藏评论的动作。
  - 总经理：全平台的 `COMMENT` 类举报（评论/回复/评价相关），可隐藏评论；`AVATAR` / `NICKNAME` 举报不进入其视图。
  - 食堂经理：仅**来源属于本餐厅**的 `COMMENT` 类举报，可隐藏评论；服务端按来源餐厅校验，不能只靠角色注解。
  - 店主：不参与举报受理与违规处置；评价页的商家回复/隐藏讨论保留（D2-1）。
- 评价/评论中的图片违规：由总经理或食堂经理删除评价（G2）或隐藏评论使其不可见；独立图片封禁/解封仍由系统管理员在图片黑名单页处理。
- 总经理的处置入口集中在举报受理页，不开放账号治理整页（D3-2 按建议确认）。
- 历史举报 `source_restaurant_id` 为空：食堂经理不可见，系统管理员与总经理可见（D3-3 按建议确认）。

**目标**

举报由管理端受理，评论/评价类举报能在受理页直接落到内容（隐藏评论、删除评价），头像/昵称类仍由系统管理员处置；食堂经理只处理本餐厅来源的评论类举报，总经理处理全平台评论类举报。

**方案**

1. **举报来源归属固化（仅 `COMMENT` 类需要）**
   - `content_report` 新增可空列 `source_window_id`、`source_restaurant_id`（迁移 `user_db` 下一版本，按项目规范首行 `SET NAMES utf8mb4;`、幂等、UTF-8 无 BOM）。
   - 提交 `COMMENT` 举报时，用 `targetId`（`discussionId`）经 comment-service 内部接口反查该讨论所属评价的 `windowId` 与 `restaurantId`，写入两列；反查失败记 NULL。`AVATAR` / `NICKNAME` 举报两列保持 NULL（不参与餐厅范围过滤）。
   - 历史数据不强制回填（NULL 即可，按上口径仅系统管理员与总经理可见）。
   - 状态：已完成——迁移、反查接口与 user-service 侧的字段、写入逻辑均已落地（见上）。
2. **角色与范围矩阵**

| 动作 | 系统管理员 | 总经理 | 食堂经理（本餐厅） | 店主 |
|---|---|---|---|---|
| 举报列表/摘要/状态流转 | ✅ 全部类型 | ✅ 仅 `COMMENT` 类（全平台） | ✅ 仅本餐厅来源的 `COMMENT` 类 | ❌ |
| 隐藏评论/回复（举报处置） | ✅ 新增动作 | ✅ | ✅ 仅本餐厅来源的讨论 | 保留在评价页的商家操作（不变） |
| 删除评价（窗口/菜品） | ❌（保持退出） | ✅ 全平台 | ✅ 本餐厅 | ❌（G2 收回） |
| 重置头像 | ✅ 不变 | ❌ | ❌ | ❌ |
| 重置昵称 | ✅ 不变 | ❌ | ❌ | ❌ |
| 图片封禁/解封（图片黑名单页） | ✅ 不变 | ❌ | ❌ | ❌ |
| 账号治理页（角色/状态/范围/余额/导入导出） | ✅ 不变 | ❌ 不开放整页 | ❌ | ❌ |

3. **接口改造**
   - `ContentReportAdministrationController`（待做）：类级角色改为 `hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER','RESTAURANT_MANAGER')`；列表、摘要按操作者过滤（系统管理员全部、总经理 `targetType=COMMENT`、食堂经理 `targetType=COMMENT` 且 `source_restaurant_id` 命中本餐厅范围）；状态处置与隐藏动作同样校验目标举报在可见范围内。`PATCH /moderation/reports/status` 增加可选处置动作参数（`HIDE_COMMENT` / `RESET_AVATAR` / `RESET_NICKNAME` / 仅标记状态），按举报类型与角色校验（`AVATAR`/`NICKNAME` 动作仅系统管理员可用），处置失败回滚状态变更。
   - 新增内部接口供 user-service 调用 comment-service 隐藏讨论（**已完成**：`POST /internal/comments/discussions/{discussionId}/hide`，内部令牌 + 来源 `REPORT:<reportId>` + 操作者 ID，以举报处置来源执行隐藏并写审计，已隐藏幂等成功；另加 `GET /internal/comments/discussions/{discussionId}/source` 反查所属评价窗口 / 餐厅，供举报落库固化归属）。
   - `UserModerationAdministrationController`（头像/昵称重置）与 `FileBlacklistAdminController`（图片黑名单）：**保持 `SYSTEM_ADMIN` 不变**，不扩展角色表达式。
   - `ReportQueueView.vue`：按角色与 `targetType` 展示处置按钮——系统管理员：隐藏评论（`COMMENT`）、重置头像（`AVATAR`）、重置昵称（`NICKNAME`）；总经理与食堂经理：仅隐藏评论（`COMMENT`），其余类型不进入视图；危险动作二次确认并说明影响面，结果反馈用服务端原文。
   - `src/admin/permissions.ts`：`REPORT_QUEUE_ALLOWED_ROLES` 增加 `GENERAL_MANAGER`、`RESTAURANT_MANAGER`；`IMAGE_BLACKLIST_ALLOWED_ROLES` 与账号治理页角色保持不变。
4. **审计**：举报状态与处置动作分别审计（`CONTENT_REPORT_RESOLVE` 扩展处置结果；隐藏讨论沿用既有审计并记录来源 reportId；头像/昵称重置沿用 `USER_AVATAR_RESET` / `USER_NICKNAME_RESET` 现有审计），记录操作者、reportId、对象标识与结果。
5. **文档同步**：`API_DOCS.md`、`user-service/README.md`、`comment-service/README.md`、管理端 `DESIGN.md` / `UX-CONTRACT.md`、`PENDING_TASKS.md` B4/B5/B6 备注（注明 2026-12-30 决策：经理只管理评论类业务内容，头像/昵称与图片封禁仍归系统管理员）。

**验收标准**

- [ ] 一条评论被举报后，系统管理员与总经理可一键隐藏，学生端立即不可见；食堂经理只能看到并隐藏本餐厅来源的 `COMMENT` 类举报。
- [ ] 头像/昵称举报仍只由系统管理员重置（升级制生效）；总经理与食堂经理调用头像/昵称重置、图片黑名单接口返回 403。
- [ ] 食堂经理跨餐厅举报不可见，直接构造处置请求被拒（403）。
- [ ] 举报状态变更与隐藏在同一操作中完成，隐藏失败时状态不错误变为已处置。
- [ ] 审计可查到「谁、因哪条举报、隐藏了哪条讨论」；`SYSTEM_ADMIN` 直接调用评价改删接口仍被拒。

---

### G4 支付管理端（P2）

**现状核实**

- `PaymentController` 只有 `POST /payments`、`GET /payments/{paymentId}`、`GET /payments/order/{orderId}`，全部 `hasRole('CUSTOMER')`。
- 管理端无 `payments` API 文件、无支付页面；订单/退款页只能看到订单侧金额与状态。
- `payment-service/README.md`：仅 `MOCK`（dev）与 `BALANCE` 两渠道；「跨服务一致性依赖幂等重试与人工核查」——但人工核查目前无查询入口。

**已确认口径（D4，2026-12-30）**：管理端只读查询支付单的可见角色为**系统管理员 + 总经理**。

**目标**

系统管理员与总经理可在管理端只读查看某订单的全部支付单（渠道、状态、渠道交易号、成功时间、回调次数、金额），用于退款核对与掉单排障；不提供修改状态或人工补单。

**方案**

1. **payment-service 新增管理端只读接口**：`GET /payments/admin/orders/{orderId}`，`hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')`，返回该订单全部支付单列表；如后续需要列表检索，再补按 `paymentNo` / 时间范围分页，不在本期。
2. **管理端**：`src/api/payments.ts` 新增 `fetchOrderPayments(orderId)`；在 `OrdersView` / `RefundQueueView` 的订单详情区展示支付单列表（只读，无操作按钮），仅对 `SYSTEM_ADMIN`、`GENERAL_MANAGER` 渲染；空状态与错误文案按页面规范克制表达。
3. **不提供**：关单、补偿重推、对账报表、真实渠道接入（另立计划）。

**接口契约与落地细节（补齐）**

- 后端新增 `PaymentAdministrationController`，类级 `@RequestMapping("/payments/admin")`，方法级 `@PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")`；本期只提供 `GET /payments/admin/orders/{orderId}`，返回该订单的全部支付单（按创建时间升序），字段沿用 `payment_db.payment` 的既有列：支付单号、支付方式、状态、金额、渠道交易号、创建时间、成功时间、回调次数、失败原因摘要；不返回学生账号等敏感信息。
- 查询以订单为唯一入口：`orderId` 由订单工作台与退款审批页透传，管理端不提供按学生、按时间范围的自由检索，避免越权拉取；订单不存在时返回 404，跨范围按后端既有订单可见性判定。
- 只读访问不写管理操作审计（读操作不属于处置动作），页面入口对非 `SYSTEM_ADMIN` / `GENERAL_MANAGER` 角色不渲染；后端角色表达式是唯一边界，前端隐藏不作为安全依据。
- 管理端落地：`src/api/payments.ts` 新增 `fetchOrderPayments(orderId)` 与 `PaymentRecord` 类型；在订单详情（`OrdersView`）与退款审批（`RefundQueueView`）的订单信息区增加只读支付单列表，不提供任何写操作按钮；无数据给空状态文案，失败用服务端原文提示。
- 与 G10 的关系：`GET /payments/{paymentId}` 的去留由 G10 决定；即使保留，管理端只走 `/payments/admin/**`，两者并存不冲突。

**验收标准**

- [ ] 系统管理员与总经理可按订单查看支付单，字段与 `payment_db` 一致；其他角色 403。
- [ ] 管理端只读，无任何状态写接口暴露。
- [ ] 学生端支付链路与既有接口契约不变。

---

### G5 跨域经营指标（P2，后续另做详细计划）

**现状核实**：`ADMIN_STATISTICS_EXPANSION_PLAN.md` 未完成项明确「`comment-service` / `coupon-service` / `stock-service` / `order-service` 各自新增管理端汇总接口（独立排期，不在统计服务内实现）」。目前管理端统计只有交易、商品、时段、渠道与收藏归属说明，没有评价、优惠券、库存、取消率维度。

**已确认（D5，2026-12-30）**：后续再做详细计划。本计划只保留登记，不排实施任务；届时先定指标清单与口径，再由各服务新增管理端汇总接口。

**边界说明（避免后续误解）**

- 本计划不承载跨域指标的接口设计、页面设计与排期。后续另立计划时按「指标清单与口径定义（指标名、统计维度、时间粒度、数据来源服务、刷新频率）→ 各服务新增管理端汇总接口 → 决定挂在经营统计页还是新增页签」的顺序推进。
- 在详细计划产出前，管理端不得出现「评价数 / 优惠券核销 / 库存周转 / 取消率」等半成品维度；现有经营统计页的指标口径保持不变。
- 依赖提示：跨域指标需要 coupon-service、stock-service、comment-service、order-service 各自暴露管理端汇总接口，而这些服务当前均无该类接口，与 G1、G2、G3 的改造点不重叠，可并行推进。

---

### G6 AI 记忆「对话确认」链路（P2，学生端，D6 已定：方案 A）

**现状核实**

- 后端：`POST /ai/memory/confirm` 已实现，来源记为 `BUSINESS_CONFIRMED`；`AiUserMemoryService` 允许来源 `USER_STATEMENT / BUSINESS_CONFIRMED / ADMIN`，禁止模型推断来源。
- 学生端：`pages/assistant/chat.uvue` 只调 `/ai/chat/stream` 与历史接口；记忆写入只在 `pages/assistant/memory.uvue` 手动 `POST /ai/memory`（`USER_STATEMENT`）；`api/ai-memory.uts` 未封装 confirm。
- ai-service 流式响应没有结构化的「待确认记忆」事件或字段，模型只在系统提示里看到已有记忆。

**方案选项（D6 于 2026-12-30 确认选 A：补齐，让学生通过对话确认记住自己的习惯）**

| 选项 | 做法 |
|---|---|
| A（补齐） | ai-service 在对话响应中下发结构化待确认记忆提议（流式新增事件类型或在结束事件附带 `memoryProposal` 字段，由提示词约束「仅在用户明确表达长期偏好且尚未记录时提议」）；学生端在对应气泡下渲染「记住：xxx / 记住 / 忽略」，确认调 `/ai/memory/confirm`，忽略不发请求；`api/ai-memory.uts` 增加封装 |
| B（暂不开放） | 在 `AI_MEMORY_PLAN.md`、`API_DOCS.md` 标注 `/ai/memory/confirm` 为预留接口，不排期；学生端保持手动管理 |

> D6 已选 A，下面的落地细节按方案 A 展开。

**落地细节（补齐）**

1. **落点选择**：放在流式 `done` 事件的数据里，不新增 SSE 事件类型。`AiChatEndpointServiceImpl` 当前只发三种事件——`delta`（`{"text": ...}`）、`done`（数据为 `AiChatResponse`）、`error`；`done` 已经承载完整响应对象，新增一个可选字段即可，旧客户端忽略未知字段不受影响；新增事件类型则要改动所有客户端的解析分支，代价与风险都不划算。
2. **响应契约**：`AiChatResponse` 是 record，实施时追加一个可选分量 `memoryProposal`（无提议为 `null`），内容只含 `content`（一句话的长期偏好，例如「不吃辣」）。所有 `new AiChatResponse(...)` 构造点（流式结束与非流式 `POST /ai/chat`）需同步补参，缺参一律传 `null`，不改变既有字段语义。
3. **提议来源**：不接受模型直接输出 JSON 作为提议。流式结束后由 ai-service 做一次轻量结构化判定（复用现有模型调用通道 + 严格输出格式约束），输出为空表示无提议；判定失败一律视为无提议，不影响本轮回答返回。
4. **触发约束**：仅在用户明确表达长期偏好且系统提示词要求「已有记忆中未出现过的习惯」时才提议；同一会话最多一条；同一用户同一内容不重复提议（比对已有 `GET /ai/memory` 列表，归一化后相同即跳过）。
5. **敏感拦截**：金额、库存、订单状态、账号与身份信息不进入提议；服务端在写入前再过一次长度与敏感内容校验，与 `AI_MEMORY_PLAN.md` 的拦截口径一致，前端不参与判定。
6. **学生端交互**：`api/ai-memory.uts` 新增 `confirmAiMemory(content)`（`POST /ai/memory/confirm`）；`chat.uvue` 在对应气泡下方渲染提议条（「记住：不吃辣」+「记住」/「忽略」）。「记住」调确认接口，成功后刷新偏好页缓存并移除提议条；「忽略」不发请求，仅在本会话内标记已忽略，不写入任何数据；确认失败保留提议条并提示服务端原文，允许重试。
7. **来源与审计**：确认写入来源固定为 `BUSINESS_CONFIRMED`（后端接口已固定），不新增来源类型；该接口已标注 `@AuditCoverageExempt`，台账本身记录来源与时间。
8. **不做**：不让模型自动写入记忆、不做一次多条提议的批量确认、不在非对话页发起提议、不改 `AI_MEMORY_PLAN.md` 之外的记忆语义。

**验收标准**

- [ ] 模型提议仅在明确偏好表达时出现，不在每轮回答都出现；确认后偏好页可见且来源为 `BUSINESS_CONFIRMED`；忽略不写库。
- [ ] 流式与非流式解析兼容；旧客户端忽略未知字段不报错。
- [ ] 敏感信息（金额、库存、订单状态）不被提议写入，与 `AI_MEMORY_PLAN.md` 的拦截口径一致。

**验证状态（2026-12-30）**：以上三条的离线部分已验证——提议只在下发 `memoryProposal` 时出现、忽略不发请求、敏感与易变事实由服务端复核拦下（`AiMemoryProposalServiceImplTest` 15 例）；流式与非流式解析兼容由学生端脚本测试覆盖（旧响应不带该字段时按空串处理）。运行期联调（真实模型触发提议、真实账号点「记住」后偏好页可见且来源为 `BUSINESS_CONFIRMED`）待授权后执行，验收条目暂不勾选。

---

### G7 知识库文档详情与检索测试（P3）

**现状核实**：管理端 `KnowledgeBaseView.vue` 支持列表、新建、编辑、启停、删除、重建索引、上传、下载原文；`fetchKnowledgeDocument`（`GET /ai/admin/knowledge/documents/{id}`）与 `GET /ai/knowledge/search` 无调用；页面只有基于已加载行的本地关键词过滤。

**已确认口径（D7，2026-12-30）**：按建议执行——可见角色与知识库现有 `AI_KNOWLEDGE_ALLOWED_ROLES` 保持一致（`SYSTEM_ADMIN`、`GENERAL_MANAGER`）。

**方案**

1. 知识库列表增加「详情」只读抽屉：展示文档元数据、切块数、索引状态、最近索引时间，复用 `fetchKnowledgeDocument`。
2. 增加「检索测试」输入框（仅只读调试）：调 `/ai/knowledge/search`（或管理端专用检索接口，按现有鉴权选择）展示命中片段与相似度，不落库、不影响线上检索。
3. 同步 `API_DOCS.md` 与 `ai-service/README.md` 的管理端入口说明。

**接口契约与落地细节（补齐）**

- 详情：`GET /ai/admin/knowledge/documents/{id}`，角色沿用 `AI_KNOWLEDGE_ALLOWED_ROLES`（`SYSTEM_ADMIN` / `GENERAL_MANAGER`）。抽屉展示标题、来源、分类、标签、启用状态、切块数、向量索引状态、最近索引时间与原文下载入口；文档不存在返回 404；索引未就绪时提示「向量索引未就绪」，不按错误处理。
- 检索测试：调用 `/ai/knowledge/search`（或管理端专用路径，实施时按现有鉴权二选一并同步文档），输入关键词后展示命中片段、相似度与来源文档标题；只读、不写库、不影响学生端帮助中心检索；是否「无结果」由服务端判定，前端不自行推断。
- 页面约束：详情抽屉与检索测试入口对非授权角色不渲染；失败展示服务端原文；结果为空给「没有命中片段」空状态，不写规则说明。
- 测试：在 `src/pages/ai/__tests__/` 增加详情与检索测试的渲染、失败与空结果分支用例。

**验收标准**

- [ ] 详情与检索测试可用，错误时展示服务端文案；不影响学生端帮助中心检索。
- [ ] 仅 `SYSTEM_ADMIN`、`GENERAL_MANAGER` 可见，其他角色接口被拒。

---

### G8 工单向量索引回填入口（P3）

**现状核实**：`POST /support/management/tickets/ai-index/backfill` 已实现并带 `TICKET_AI_INDEX_BACKFILL` 审计，角色为 `SYSTEM_ADMIN` / `GENERAL_MANAGER`；管理端 `src/api/tickets.ts` 的 `backfillTicketIndex(beforeId, limit)` 已封装但无页面调用。

**方案**

1. `TicketsView.vue` 对 `SYSTEM_ADMIN` / `GENERAL_MANAGER` 增加「补齐向量索引」操作：二次确认，展示本次处理数量与下一个 `beforeId`；单次只跑一批，由操作者决定是否继续，避免页面长时间占用。
2. 结果与错误按页面规范展示，不写说明性长文。

**接口契约与落地细节（补齐）**

- 接口：`POST /support/management/tickets/ai-index/backfill`，请求体 `{ "beforeId": <可选>, "limit": <可选> }`，角色 `SYSTEM_ADMIN` / `GENERAL_MANAGER`，既有审计动作 `TICKET_AI_INDEX_BACKFILL` 保持不变；响应返回本次处理条数与下一个游标 `beforeId`。
- 交互：按钮放在工单页工具区，仅上述角色可见；点击后二次确认「将按游标补齐一批工单的向量索引」，执行中按钮禁用；完成后展示「本次处理 N 条，下一批游标 X」，由操作者决定是否继续。
- 边界：单次只跑一批，页面不轮询、不自动续跑；失败展示服务端原文并保留游标，便于原游标重试。

**验收标准**

- [ ] 单批执行返回处理数量与游标；重复执行幂等；无权限角色不显示且接口拒绝。
- [ ] 审计可查。

---

### G9 语义搜索（已核实：S1 已接入，不列为缺口）

**复核结论（2026-12-30）**：此前「学生端未启用语义检索」的判断有误，S1 语义混合检索已经接入主搜索链路。

- 学生端 `pages/search/search.uvue` 的 `runSearch` 同时传 `q` 与 `naturalQuery`（`searchProducts(state.submittedKeyword, targetPage, PAGE_SIZE, queryId, state.submittedKeyword)`），`api/search.uts` 在 `naturalQuery` 非空时拼入请求。
- 后端 `GET /search/products`（`ProductSearchController`）调用 `ProductHybridSearchService.search(keyword, naturalQuery, ...)`；`search.hybrid.enabled` 默认 `true`（`search-service/src/main/resources/application.yml` 第 67 行），另有 `intent-enabled`、`taste-filter-enabled` 开关，失败按矩阵降级为纯关键词。
- `S1_SEMANTIC_HYBRID_SEARCH_PLAN.md` §17 已回填 2026-12-24 实施记录：查询理解、向量召回、RRF 融合、实时回查、`naturalQuery` 扩展与学生端接入均已完成；剩余为运行期验收、离线评测对比与灰度（属验证项，不是功能缺口）。
- 唯一无消费者的是独立的 `GET /search/products/semantic`（`SemanticProductSearchController`），属于被 `/search/products` 混合链路取代的遗留接口，并入 G10 清理。

---

### G10 遗留 / 兼容接口收口（P3）

| 接口 | 现状 | 建议 |
|---|---|---|
| `GET /products/{productId}/rating`（product-service 评分投影） | 与 `GET /comments/products/{productId}/rating` 重复，全仓无调用方 | 确认无外部消费者后删除；若保留需在文档标注用途 |
| `GET /payments/{paymentId}` | 学生端只用 `/payments/order/{orderId}` | 确认后删除或标注保留原因 |
| `GET /orders/rankings/sales`（order-service） | 旧客户端兼容路径，转发到统计服务 | 保留，在 `API_DOCS.md` 标注兼容与计划废弃时间 |
| `POST /auth/account-activation/verify` | 历史验证码邮件兼容，`API_DOCS.md` 已写明 | 保留，不清理 |
| `GET /search/products/semantic`（search-service） | 混合检索已并入 `/search/products`，该独立接口无前端调用 | 确认无其他调用后下线，或标注为内部/调试接口 |
| `/ai/vectors/**`（dev 调试） | 仅开发调试 | 保留，确认生产 profile 不暴露 |

**清理判据与执行顺序（补齐）**

- 删除前必须全仓检索并留存结果：分别检索 `/products/{productId}/rating`、`/comments/products/{productId}/rating`、`/payments/{paymentId}`、`/search/products/semantic` 的字面路径与对应方法名，范围覆盖后端各服务 `src/`、管理端 `src/`、学生端 `api/` 与 `pages/`、`docs/`、`scripts/` 及工具脚本；命中项逐条确认是注释、文档还是真实调用，再决定处理方式。
- 判据：只有「无任何调用方、且无对外文档承诺」的接口才删除；涉及第三方或旧版本兼容的一律保留，并在 `API_DOCS.md` 写明保留原因与计划废弃时间。
- 执行顺序：先做文档标注（无行为变更、可独立提交），再删代码（每删一个接口单独一次提交，便于回滚）。
- `/orders/rankings/sales` 与 `/auth/account-activation/verify` 属兼容接口，本期只做文档标注，不改行为。
- `/search/products/semantic` 下线前确认 S1 链路在 `search.hybrid.enabled=false` 时仍能回落到纯关键词检索（当前实现如此），并同步 `docs/services/search/SEARCH_SERVICE.md` 的接口表。

**验收标准**：删除项需全仓（含 `docs/`、脚本、Postman）检索无引用；保留项在文档有明确说明。

---

### G11 文档一致性（P3，随各批次）

- `comment-service/README.md` 首段与已知限制仍写「无删除功能，无商家回复功能」，与 `CommentController` 软删除、`ReviewDiscussionController` 讨论/官方回复不符，随 G2 一并修正。
- 管理端 `README.md`「暂缓能力」仍称「订单管理暂缺商家数据范围的运营队列；库存、支付暂缺管理端接口；销量榜不展示给范围受限的经理」——订单队列、报表已上线，需按现状改写；库存、支付在 G1/G4 落地后更新。
- `PENDING_TASKS.md` 的 A4 走查清单与现状核对后更新状态；B1（系统管理员退出评价管理）备注补充 2026-12-30 的 D2 调整（总经理、食堂经理管理评价改删，店主收回）。

**改写判据（补齐）**

- 逐份按「现状 → 差异」改写，不整段重写：先读当前实现与接口清单，再改 README 与设计文档中的能力描述，避免把未落地的能力写成已具备。
- 重点核对项：`comment-service/README.md` 首段与已知限制；管理端 `README.md`「暂缓能力」四条；`docs/architecture/api/API_DOCS.md` 的角色矩阵与接口表；`docs/database/DATA_DICTIONARY.md` 新增列（`content_report.source_window_id`、`content_report.source_restaurant_id`）；`PENDING_TASKS.md` 的 A4 与 B1 / B4 / B5 / B6 备注。
- 每次文档改动随对应代码提交一起进行，不单独攒一次「文档大扫除」，便于回溯某句描述由哪个行为变化引入。

---

## 4. 实施批次与依赖

| 批次 | 内容 | 依赖 |
|---|---|---|
| 批次一（P1） | G1 库存管理、G2 评价管理端与角色调整、G3 举报处置闭环 | G3 依赖 G2（评价删除）与举报来源归属迁移；G1 无前置 |
| 批次二（P2） | G4 支付只读查询、G6 AI 记忆确认 | G4 口径已定（系统管理员 + 总经理）；G6 已定方案 A（对话内提议 + 用户确认写入 `BUSINESS_CONFIRMED`） |
| 批次三（P3） | G7 知识库详情/检索测试、G8 工单索引回填、G10 遗留接口收口、G11 文档修正 | 无强依赖 |
| 后续另立计划 | G5 跨域经营指标 | D5 已定：后续再做详细计划 |
| 已核实非缺口 | G9 语义搜索 | S1 已通过 `/search/products` 的 `naturalQuery` 接入，遗留独立接口并入 G10 清理 |

批次一当前进度（2026-12-30 核对）：G1、G2、G3 均已实现并通过运行期验收（G3 的迁移、comment-service 内部接口、user-service 来源固化与角色收敛、管理端处置动作、文档同步全部完成）。

批次二当前进度（2026-12-30 核对）：G4、G6 均已实现并通过运行期验收——G4 的支付只读接口、管理端只读对话框与角色文档同步完成；G6 的 ai-service 提议下发、学生端确认交互与三份文档同步完成。

批次三当前进度（2026-12-30）：G7、G8 管理端功能与单测已实现，G10 遗留/兼容接口收口（删除与文档标注）已完成，G11 文档一致性核对完成（`comment-service/README.md`、管理端 `README.md`、`API_DOCS.md`、`product-service/README.md`、`COMMENT_SERVICE.md`）；仅 RT-8 运行期项待执行。

---

## 5. 决策记录

### 5.1 已确认（2026-12-30 用户确认）

| 编号 | 决策点 | 结论 |
|---|---|---|
| D1 | 库存调整权限与语义 | **只允许店主（`STALL_MANAGER`）设置库存**，按窗口范围；食堂经理、总经理、系统管理员不开放调整。设置语义默认支持「设为指定可售数 / 售罄(0) / 补货」，允许未配置库存菜品首次设置，不自动联动菜品上下架 |
| D2 | 评价改删与窗口评价删除 | 评价修改/删除（窗口评价 + 菜品评价）**只由总经理（全平台）与食堂经理（本餐厅）管理**，**收回店主权限**；窗口评价删除把总经理加回后端角色表达式与范围判定；菜品评价同口径；**店主可以回复、不能改删**（D2-1 已确认） |
| D3 | 举报与违规处置 | **修订（2026-12-30）**：经理（总经理、食堂经理）**只管理评论/评价类业务内容**（举报受理中仅 `COMMENT` 类：隐藏评论、删除评价）；**头像、昵称仍由系统管理员管理**（重置头像、重置昵称接口与账号治理页不变）；**图片黑名单封禁/解封也保持系统管理员**；系统管理员保留全部类型举报受理与既有处置能力，并新增隐藏评论动作；总经理看全平台 `COMMENT` 类举报，食堂经理仅本餐厅来源的 `COMMENT` 类；总经理入口集中在举报受理页，不开放账号治理整页（D3-2 确认）；历史举报归属为空时食堂经理不可见、系统管理员与总经理可见（D3-3 确认） |
| D4 | 支付单只读查询角色 | **系统管理员 + 总经理** |
| D5 | 跨域经营指标 | 后续另做详细计划，本计划只保留登记 |
| D6 | AI 记忆「对话确认」是否补齐 | **选方案 A（补齐）**：助手在对话中识别用户明确表达的习惯/长期偏好并下发待确认提议，用户点「记住」才调 `/ai/memory/confirm` 写入（来源 `BUSINESS_CONFIRMED`），点「忽略」不写库；仅在明确偏好表达且尚未记录时提议，敏感信息不提议 |
| D7 | 知识库详情与检索测试角色 | 与 `AI_KNOWLEDGE_ALLOWED_ROLES` 一致：`SYSTEM_ADMIN` + `GENERAL_MANAGER` |

### 5.2 待确认 / 待细化

暂无待拍板决策项；G5 的指标清单与口径在后续另立详细计划时确定。

> D2-1（店主保留回复/隐藏、不能改删）、D3-1（经理不参与图片封禁，仍归系统管理员）、D3-2（总经理入口放举报受理页）、D3-3（历史举报归属为空仅系统管理员与总经理可见）已于 2026-12-30 确认并并入 D2 / D3 与 G3 方案。

---

## 6. 通用实施约定（沿用项目规范）

- 迁移脚本（G3 举报来源列）：首条可执行语句 `SET NAMES utf8mb4;`，UTF-8 无 BOM，幂等，执行后以 `information_schema.columns` 的 HEX 比对注释无双重编码；先在开发库核验并记录结果。
- 新增及修改代码必须配套详细中文注释，解释职责、边界、权限、事务、幂等、并发与失败行为；同步检查相关既有实现。
- 未经当前请求明确授权，不运行 Maven、不启动/重启服务；静态编译与前端脚本测试可作为提交前检查，运行期联调单独列出并如实记录。
- 权限同时由后端接口与数据范围保障，前端隐藏入口不当作安全边界；所有管理写操作接入 `@Audited`；角色表达式改动必须同步服务层范围判定（例如 `ReviewAuthorityServiceImpl.hasAnyManagerRole` 与 `coversWindow` 必须同时成立）。
- 前端页面文案克制：只保留字段、状态、动作与结果反馈，不写规则说明或设计意图。
- 管理端页面涉及角色菜单时，同步更新 `src/admin/permissions.ts`、路由与 `UX-CONTRACT.md`；学生端改动同步 `DESIGN.md` / `UX-CONTRACT.md` 与脚本测试。
- 提交按功能/职责拆分，提交信息使用中文，不署名或标注任何 AI/agent 名称。

---

## 7. 验证与验收

### 7.1 提交前静态检查

每个批次完成后至少完成：

- [ ] 后端静态编译通过（不运行 Maven）；受影响模块的单元测试代码补齐并静态编译通过。
- [ ] 管理端 `npm run type-check` 与相关单测通过；涉及学生端时运行对应 `scripts/test-*.cjs`。
- [ ] 新增/修改接口的权限矩阵逐条核对（越权 403/404、数据范围收敛、被收回角色确认 403）。
- [ ] 审计动作名称、目标与结果可在系统日志页查到（管理端写操作）。
- [ ] 文档同步：`API_DOCS.md`、对应服务 README、`DATA_DICTIONARY.md`（如新增表/列）、管理端/学生端设计文档。
- [ ] 运行期联调项单独列出（启动服务、真实账号、真实数据），未执行不标为已验收。

### 7.2 运行期验收清单（2026-12-30 已执行批次一、二）

前置条件：需用户明确授权启动服务与真实调用（构建与启动属受限操作）。按顺序逐项执行并记录结果，未执行项不勾选。

**执行结果（2026-12-30）**：RT-1~RT-7、RT-9 共 94 项断言全部通过（脚本 `.local/run_batch12_acceptance.py`，结果 `.local/acceptance_results.json`）；RT-8 属批次三，未执行。运行期发现并修复：① comment-service 安全过滤链未放行 `/internal/**` 导致举报来源反查与隐藏评论 401；② payment-service 启动缺少 product-api Feign 扫描；③ comment-service MongoDB 配置前缀在 Boot 4 失效；④ 审计快照 JsonNode 经 RocketMQ binder 序列化退化为布尔字段、审计 SpEL 因编译缺少 `-parameters` 求值失败、`targetType` 未支持 SpEL；⑤ V21 迁移注释误带 `COMMENT ` 前缀；⑥ 不支持的方法（如对只读支付接口 POST）被兜底为 500，已改为 405。

| 编号 | 场景 | 步骤要点 | 通过判据 |
|---|---|---|---|
| RT-1 | 库存调整 | 店主为自己档口某菜品设置库存 → 学生端刷新查看 → 重复提交同一 `requestId` | 学生端库存与售罄状态同步；`stock_flow` 只有一条 `ADMIN_ADJUST` |
| RT-2 | 库存越权 | 用食堂经理、总经理、系统管理员账号调调整接口 | 调整全部 403；只读列表按各自数据范围返回 |
| RT-3 | 评价改删 | 总经理删本平台菜品评价；食堂经理删本餐厅评价；店主调同一接口 | 经理成功、店主 403；学生端列表与评分汇总同步 |
| RT-4 | 举报闭环 | 学生端提交 `COMMENT` 举报 → 管理端按角色查看 → 执行隐藏评论 | 食堂经理只看得到本餐厅来源；隐藏后学生端不可见；审计可查 |
| RT-5 | 举报失败回滚 | 构造内部隐藏接口失败 | 举报状态不变为「已处置」 |
| RT-6 | 支付只读 | 总经理与系统管理员查订单支付单；其他角色调用 | 前两者可见，其余 403 |
| RT-7 | AI 记忆提议 | 对话中表达长期偏好 → 出现提议 → 点「记住」；另一轮点「忽略」 | 偏好页可见且来源 `BUSINESS_CONFIRMED`；忽略不写库 |
| RT-8 | 知识库与工单 | 打开详情抽屉、执行检索测试；跑一批工单索引回填 | 展示正确；回填返回处理条数与下一个游标 |
| RT-9 | 迁移幂等 | 在开发库重复执行 V21 | 不报错，列与索引不重复创建 |

记录模板：场景编号、执行时间、账号与角色、请求与响应的关键字段、结果（通过 / 失败）、失败时服务端原文与堆栈要点。

---

## 8. 任务清单

### 批次一

- [x] G1-1 stock-service：新增管理调整内部接口（`ADMIN_ADJUST` 流水、幂等、行锁、缓存失效）；补单测
- [x] G1-2 stock-api：新增 `StockAdminClient` 与 DTO
- [x] G1-3 product-service：管理端库存只读查询（店主 + 食堂经理）与调整接口（仅 `STALL_MANAGER`），窗口范围校验、`@Audited`；补单测
- [x] G1-4 管理端：`WindowCatalogView.vue` 库存列与调整弹窗（仅店主可操作，二次确认、错误展示）；补单测与类型检查
- [x] G1-5 文档：`API_DOCS.md`、`stock-service/README.md`、`product-service/README.md`、管理端文档
- [x] G2-1 comment-service：窗口评价与菜品评价改删角色调整为 `CUSTOMER` + `RESTAURANT_MANAGER` + `GENERAL_MANAGER`，`hasAnyManagerRole` 移除 `STALL_MANAGER`、加入 `GENERAL_MANAGER`；补单测（总经理可删、店主被拒、食堂经理限范围）
- [x] G2-2 comment-service：管理端菜品评价列表接口（范围收敛、游标分页、筛选）；补单测
- [x] G2-3 管理端：`reviews.ts` 增 `listProductComments`、`deleteProductComment`、`deleteWindowReview`；`ReviewsView.vue` 增菜品评价页签、删除按钮（仅总经理/食堂经理可见）、讨论抽屉复用
- [x] G2-4 管理端单测与类型检查；文档同步（含 `comment-service/README.md` 过时描述、`COMMENT_SERVICE.md` 角色矩阵、`PENDING_TASKS.md` B1 备注）
- [x] G3-1 迁移：`content_report` 增加 `source_window_id`、`source_restaurant_id`（`user_db` 的 `V21__add_content_report_source_scope.sql`），已在开发库执行并核验——两列（`BIGINT UNSIGNED NULL`）与索引 `idx_content_report_source_restaurant` 齐全，注释 `HEX` 为正常 UTF-8；脚本待提交
- [x] G3-2 comment-service：举报处置用内部隐藏接口（内部令牌、来源标注、幂等、审计）与按讨论反查所属评价窗口/餐厅的内部接口——`CommentModerationInternalController` 的 `/internal/comments/discussions/{discussionId}/source` 与 `/hide` 已实现，含 `ReviewDiscussionReportHideTest`
- [x] G3-3 user-service：`content_report` 的模型、Mapper、Service 增加 `sourceWindowId` / `sourceRestaurantId`，提交 `COMMENT` 举报时经内部接口反查并写入归属（反查失败记 NULL；`AVATAR` / `NICKNAME` 保持 NULL）
- [x] G3-4 user-service：`ContentReportAdministrationController` 类级角色放开为 `SYSTEM_ADMIN` / `GENERAL_MANAGER` / `RESTAURANT_MANAGER`，列表与摘要按角色及 `source_restaurant_id` 收敛；`PATCH /moderation/reports/status` 增加 `HIDE_COMMENT` 等处置动作、类型与角色校验、失败回滚状态；头像 / 昵称重置接口保持 `SYSTEM_ADMIN` 不变；补单测
- [x] G3-5 管理端：`permissions.ts` 仅 `REPORT_QUEUE_ALLOWED_ROLES` 增加 `GENERAL_MANAGER`、`RESTAURANT_MANAGER`（`IMAGE_BLACKLIST_ALLOWED_ROLES` 不变）；`ReportQueueView.vue` 按角色与 `targetType` 展示处置动作（系统管理员：隐藏评论/重置头像/重置昵称；总经理与食堂经理：仅隐藏评论），二次确认与结果反馈；补单测与类型检查
- [x] G3-6 文档：`API_DOCS.md`、`user-service/README.md`、`comment-service/README.md`、管理端文档、`PENDING_TASKS.md` B4/B5/B6 备注（注明经理不接管头像/昵称与图片封禁）

### 批次二

- [x] G4-1 payment-service：`PaymentAdministrationController` 提供 `GET /payments/admin/orders/{orderId}`（`SYSTEM_ADMIN` / `GENERAL_MANAGER`）；新增 `PaymentAdminQueryServiceImpl`、`PaymentAdminOperatorScope`、`PaymentAdminRecordVO`、`scope/DefaultDataScopeService`（范围事实取自 user-service、档口归属取自 product-service），内部订单契约补 `windowId`；补单测 10 例
- [x] G4-2 管理端：新增 `src/api/payments.ts`（`fetchOrderPayments` + `PaymentRecord`）、`src/admin/payment-display.ts`（渠道与状态中文名）、`src/components/PaymentRecordsDialog.vue`（只读对话框）；订单工作台行内「支付单」按钮与退款审批弹窗内的支付单区块，仅系统管理员与总经理渲染；补 API 单测
- [x] G4-3 文档与权限矩阵核对：`API_DOCS.md` 增「支付管理端只读查询」章节、`payment-service/README.md` 增管理端只读小节与接口清单行、管理端总经理与系统管理员角色文档同步；并修正上一轮 G3 遗漏的 `permissions.test.ts` 侧栏断言
- [x] G6-1 确定 D6 决策：选方案 A（补齐）
- [x] G6-2 ai-service：`AiChatResponse` 新增可选分量 `memoryProposal`（`AiMemoryProposalVO`，无提议为 `null`）；新增 `AiMemoryProposalServiceImpl`（偏好表达闸门避免多余模型调用、`SET NX` 会话占位实现同会话一条、严格 JSON 输出格式约束、服务端长度与敏感与易变事实复核、失败一律按无提议降级）；敏感判定收敛到 `AiMemoryContentPolicy` 并与写入路径共用（判定先于脱敏）；判定调用独立场景码 `memory_proposal` 计入审计与指标且不额外扣用户配额；补单测 `AiMemoryProposalServiceImplTest` 15 例
- [x] G6-3 学生端：`api/ai-memory.uts` 增 `confirmAiMemory`（`POST /ai/memory/confirm`）与偏好变更标记；`api/ai-assistant.uts` 的 `AssistantAnswer` 增 `memoryProposal` 并从结束事件与非流式响应解析；`chat.uvue` 在助手气泡下渲染「记住：xxx」提议条与「记住 / 忽略」交互（记住成功收起并置变更标记，失败保留并展示服务端原文可重试，忽略不发请求仅本会话收起）；偏好页按变更标记刷新；新增 `scripts/test-ai-memory-proposal.cjs`，并回归 `test-ai-memory`、`test-ai-assistant`、`test-chat`、`test-chat-local`
- [x] G6-4 文档：`AI_MEMORY_PLAN.md` 增 §17（落点、判定链路、判定口径收敛、学生端交互、验证边界）；`API_DOCS.md` 增「AI 长期记忆「对话确认」链路（2026-12-30）」章节（响应新增 `memoryProposal` 字段、确认写入接口、相关接口）；学生端 `DESIGN.md` 增「助手对话的记忆提议条（2026-12-30）」

### 批次三

- [x] G7-1 管理端：知识库详情抽屉 + 检索测试（`SYSTEM_ADMIN`、`GENERAL_MANAGER`）；补单测——`ai-knowledge.ts` 扩 `fetchKnowledgeDocument`/`searchKnowledge`/`downloadKnowledgeOriginal`，新增 `knowledge-tools.ts`（角色门禁、详情视图、检索请求与命中视图、错误文案）与 `KnowledgeBaseView.vue` 详情抽屉/检索测试区，单测 `knowledge-tools.test.ts`
- [x] G8-1 管理端：工单页补齐向量索引入口（二次确认、单批执行、结果展示）；补单测——`tickets.ts` 扩 `backfillTicketIndex`，新增 `ticket-backfill.ts`（角色门禁、批次语义、结果摘要、失败文案）与 `TicketsView.vue` 工具栏按钮/确认框/单批执行，单测 `ticket-backfill.test.ts`
- [x] G10-1 全仓检索确认无调用后删除 `/products/{productId}/rating`、`/payments/{paymentId}`（或标注保留）——两个接口均已删除，残留文档引用（`product-service/README.md`、`COMMENT_SERVICE.md`）已同步清理
- [x] G10-2 `API_DOCS.md` 标注 `/orders/rankings/sales` 兼容与废弃计划、`verify` 兼容说明——新增「遗留 / 兼容接口收口（G10，2026-12-30）」章节
- [x] G10-3 确认 `/search/products/semantic` 下线或标注内部（S1 已通过 `/search/products` 的 `naturalQuery` 接入，见 G9）——控制器与服务已删除，`SEARCH_SERVICE.md` 接口表已无该入口，`API_DOCS.md` 标注下线依据
- [x] G11-1 修正 `comment-service/README.md`、管理端 `README.md`、核对 `PENDING_TASKS.md` A4——`comment-service/README.md`「已知限制」与首段已按现状；管理端 `README.md`「暂缓能力」已改写；`PENDING_TASKS.md` A4 走查清单与现状一致（运行期走查仍未执行）

### 后续

- [ ] G5-1 跨域经营指标：另行输出详细计划（指标清单、口径、接口、页面）

---

### 8.1 接口契约附录（本次新增或变更的对外接口）

| 服务 | 方法与路径 | 角色 | 审计 | 状态 |
|---|---|---|---|---|
| stock-service | `PUT /internal/stocks/admin/windows/{windowId}/products/{productId}` | 内部令牌（product-service 调用） | 写 `stock_flow`（`ADMIN_ADJUST`） | 已实现 |
| product-service | `GET /products/admin/windows/{windowId}/stocks` | `STALL_MANAGER` / `RESTAURANT_MANAGER` | 只读，不审计 | 已实现 |
| product-service | `PUT /products/admin/windows/{windowId}/products/{productId}/stock` | `STALL_MANAGER` | `@Audited` | 已实现 |
| comment-service | `GET /comments/admin/products` | `RESTAURANT_MANAGER` / `GENERAL_MANAGER` | 只读，不审计 | 已实现 |
| comment-service | `PUT` / `DELETE /comments/{commentId}` | `CUSTOMER` / `RESTAURANT_MANAGER` / `GENERAL_MANAGER` | 写审计 | 角色已调整 |
| comment-service | `PUT` / `DELETE /comments/window-reviews/{reviewId}` | 同上 | 写审计 | 角色已调整 |
| comment-service | `GET /internal/comments/discussions/{discussionId}/source` | 内部令牌 | 无 | 已实现 |
| comment-service | `POST /internal/comments/discussions/{discussionId}/hide` | 内部令牌 | 写审计 | 已实现 |
| user-service | `content_report` 增加 `source_window_id` / `source_restaurant_id` 两列 | — | — | 迁移已执行 |
| user-service | `GET /moderation/reports`、`GET /moderation/reports/summary`、`PATCH /moderation/reports/status`（增加处置动作） | 待改为 `SYSTEM_ADMIN` / `GENERAL_MANAGER` / `RESTAURANT_MANAGER` | 写审计 | 待做 |
| payment-service | `GET /payments/admin/orders/{orderId}` | `SYSTEM_ADMIN` / `GENERAL_MANAGER` | 只读 | 待做 |
| ai-service | `POST /ai/chat`、`POST /ai/chat/stream` 的响应新增 `memoryProposal` | `CUSTOMER` | 对话调用另有审计 | 待做 |
| ai-service | `POST /ai/memory/confirm` | `CUSTOMER` | `@AuditCoverageExempt`，台账记录来源与时间 | 已存在，待前端接入 |

---

### 8.2 数据库迁移清单

| 脚本 | 库 | 内容 | 幂等方式 | 核验方式 | 状态 |
|---|---|---|---|---|---|
| `docs/database/migrations/user_db/V21__add_content_report_source_scope.sql` | `user_db` | `content_report` 增加 `source_window_id`、`source_restaurant_id` 与组合索引 `idx_content_report_source_restaurant` | 按 `information_schema` 判断后再执行 DDL，重复执行不报错 | `SELECT column_name, HEX(column_comment) FROM information_schema.columns WHERE table_schema='user_db' AND table_name='content_report'`；注释以 `E4`–`E9` 开头为正常中文，`C3` 开头即双重编码 | 已在开发库执行并核验（两列与索引齐全，注释字节正常）；脚本待提交 |
| `docs/database/migrations/statistics_db/V8__create_favorite_ranking_tables.sql` | `statistics_db` | 收藏榜单投影表（并行工作面，非本计划范围） | — | — | 不在本计划内 |

回滚方式：G3 两列允许为 NULL，回滚只需停止写入来源字段（代码回退），无需删列；确需删列时先 `ALTER TABLE content_report DROP INDEX idx_content_report_source_restaurant`，再 `DROP COLUMN`。

---

### 8.3 风险与回滚

| 风险 | 影响面 | 触发条件 | 回滚动作 |
|---|---|---|---|
| 评价改删收权（D2）打断既有商家操作 | 店主此前可删评价，改后 403 | 管理端或外部流程仍按旧角色操作 | 恢复 `CommentController` / `WindowReviewController` 的角色表达式与 `ReviewAuthorityServiceImpl.hasAnyManagerRole` 判定，单模块回退即可 |
| 举报范围依赖来源归属 | 食堂经理看不到本餐厅举报 | `source_restaurant_id` 未写入或反查失败 | 来源字段允许 NULL（食堂经理不可见），必要时回退为仅系统管理员与总经理可见 |
| 隐藏评论与状态流转不同步 | 举报显示「已处置」但内容仍可见 | 内部隐藏接口调用失败 | 状态变更放在隐藏成功之后，失败即回滚状态 |
| 库存调整并发 | 同一库存行并发调整或与下单竞争 | 乐观版本冲突 | `version` 冲突时返回冲突错误，不覆盖他人调整 |
| AI 记忆提议误触发 | 学生端频繁出现「记住」提示 | 提示词约束失效 | 关闭提议开关即回到无提议，不影响回答内容 |
| 管理端放开角色后越权 | 经理看到范围外数据 | 只在前端做了过滤 | 服务端过滤为准，前端隐藏不作为边界 |

回滚原则：每个批次单独提交，角色表达式、过滤逻辑、页面入口各自可独立回退；数据结构改动优先「加列不删列」，保证回退不需要 destructive migration。

---

### 8.4 并行工作面与提交提示

- 当前工作区除本计划外还有一条「收藏榜单」线在改：`statistics-service` 新增收藏投影与榜单接口、`user-service` 新增收藏事件导出、`statistics_db` 新增 `V8` 迁移、管理端与学生端榜单页。该线与本计划的文件冲突面很小，但同属未提交改动，**提交时按职责拆分，不要把两条线混进一次提交**。
- `docs/plans/system/` 目录目前整体未纳入版本管理，本文件提交时需一并 `git add`。
- `.local/` 下的临时产物（一次性迁移执行器、只读检查程序、阶段导出副本）不入库；`.local/stage-export-b4|b5` 是整项目副本，会被 IDEA 与 Maven 扫描识别，建议移出仓库再提交。
- G3 的代码与文档改动已全部落地，提交顺序建议 `comment-service` → `user-service` → 管理端 → 文档，避免同一次提交跨四个仓库产生耦合；管理端与后端各自的「收藏榜单」线改动不要混进 G3 的提交。
- G3 运行期联调尚未执行（真实账号越权 403、隐藏评论生效、举报站内信送达），需用户授权启动服务与真实调用；本轮未运行 Maven。

---

## 9. 修订记录

| 日期 | 修订 |
|---|---|
| 2026-12-30 | 初稿：审查产出，G1–G11 与 D1–D8。 |
| 2026-12-30 | 按用户确认更新 D1（仅店主设库存）、D2（评价改删只留总经理与食堂经理，收回店主；窗口评价删除加回总经理）、D3（举报由管理端处置，违规处置扩展至总经理与食堂经理限本餐厅范围）、D4（系统管理员 + 总经理）、D5（后续另做计划）、D7（与知识库角色一致）；G1/G2/G3/G4 方案与任务清单同步改写。 |
| 2026-12-30 | 复核修正 G9：S1 语义混合检索已通过 `/search/products` 的 `naturalQuery` 接入（学生端 `search.uvue` 已传参，`search.hybrid.enabled` 默认 `true`，S1 计划 §17 有实施回填），撤销原「语义搜索未启用」结论与 D8 决策项；无消费者的 `/search/products/semantic` 并入 G10 清理。 |
| 2026-12-30 | 按用户确认修订 D3：经理只管理评论/评价类业务内容，头像、昵称仍由系统管理员管理，图片黑名单也保持系统管理员；举报受理按角色分型（系统管理员全部类型、总经理 `COMMENT` 全平台、食堂经理本餐厅来源 `COMMENT`）；D2-1 确认店主可回复不能改删；D3-2/D3-3 按建议确认；G3 方案、角色矩阵、验收与任务清单同步改写（移除 file-service 与头像/昵称权限扩展任务）。 |
| 2026-12-30 | 用户确认 D6 选方案 A：G6 定为补齐 AI 记忆对话确认链路（对话内提议 + 用户确认写入 `BUSINESS_CONFIRMED`），更新文档状态、§2 G6 行、§3 G6、§4 批次二、§5.1/§5.2、§8 任务 G6-1~G6-3；全部决策项已关闭。 |
| 2026-12-30 | 按代码与开发库核对补齐文档：新增 §2.1 进度速览、§7.2 运行期验收清单、§8.1–§8.4 接口契约附录 / 迁移清单 / 风险与回滚 / 并行工作面；G1、G2 补实施结果回填；G3 补当前进度与剩余工作，并按实际把 G3-1（迁移已在开发库执行并核验）、G3-2（comment-service 内部接口已实现）标记为完成，剩余拆为 G3-3~G3-6；G4、G6、G7、G8 补落地细节与接口契约，G5 补边界说明，G10 补清理判据，G11 补改写判据。 |
| 2026-12-30 | G6 实施完成并同步文档：ai-service 新增 `AiMemoryProposalService(Impl)` 与 `AiMemoryProposalVO`，`AiChatResponse` 增可选分量 `memoryProposal`（无提议为 `null`，流式 `done` 与非流式共用同一契约，不新增 SSE 事件类型）；敏感与注入判定收敛到 `AiMemoryContentPolicy` 并与写入路径共用，新增易变业务事实与账号身份信息两类仅用于提议闸门的判定；判定顺序改为「先判定、后脱敏」（原实现先脱敏会把手机号替换成占位符从而绕过拦截，由新增单测发现并修复）。学生端 `api/ai-memory.uts` 增 `confirmAiMemory` 与偏好变更标记，`api/ai-assistant.uts` 解析 `memoryProposal`，`chat.uvue` 渲染「记住：xxx」提议条与「记住 / 忽略」交互，偏好页按变更标记刷新。文档同步 `AI_MEMORY_PLAN.md` §17、`API_DOCS.md` 新章节与学生端 `DESIGN.md`。验证：ai-service 主源码 193 文件离线编译通过、42 个测试类 242 例离线跑测通过，学生端新增与回归脚本测试通过；运行期联调待授权。 |
| 2026-12-30 | G3 实施完成并同步文档：user-service 固化举报来源（`source_window_id` / `source_restaurant_id`，反查失败留空不阻断举报）、`ContentReportAdministrationController` 放开三角色、受理按角色与数据范围双重收敛、`PATCH /moderation/reports/status` 增加 `HIDE_COMMENT` / `RESET_AVATAR` / `RESET_NICKNAME` 处置动作（动作先执行成功才改状态，失败整体回滚）；管理端 `REPORT_QUEUE_ALLOWED_ROLES` 放开三角色并按对象类型渲染处置按钮；`API_DOCS.md`、`user-service/README.md`、`comment-service/README.md`、`PENDING_TASKS.md` B4/B5/B6、管理端三份角色文档与页面计划同步；G3-3~G3-6 标记完成。过程中修复真实缺陷：受理接口原先只校验数据范围、未校验举报类型，经理可绕过列表直接构造请求处置头像/昵称举报，已在 `ReportVisibility.covers` 增加类型限制并由单测覆盖。 |
| 2026-12-30 | 批次一、二运行期验收：RT-1~RT-7、RT-9 共 94 项断言全部通过；同步修复 comment-service 内部路径放行、审计快照序列化与 SpEL 参数名、405 响应映射、V21 注释前缀，并回填 §2.1、§4、§7.2。 |
| 2026-12-30 | 批次三完成并同步文档：G7 管理端知识库详情抽屉与检索测试（`knowledge-tools.ts` + `KnowledgeBaseView.vue`，单测）、G8 工单向量索引回填入口（`ticket-backfill.ts` + `TicketsView.vue`，单测）已实现；G10 收口删除 `/products/{productId}/rating`、`/payments/{paymentId}`、`/search/products/semantic`，保留并标注 `/orders/rankings/sales`、`/auth/account-activation/verify`，`API_DOCS.md` 增「遗留 / 兼容接口收口（G10，2026-12-30）」章节并清理 `product-service/README.md`、`COMMENT_SERVICE.md` 的陈旧引用；G11 完成管理端 `README.md`「暂缓能力」改写与文档一致性核对。更新状态行、§2.1、§4、§8 任务勾选；RT-8 运行期项待执行。 |
