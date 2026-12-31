# 接口文档（OpenAPI / Swagger）使用说明

本项目已集成 springdoc-openapi（`2.9.1`），接口文档与代码同源：改动 Controller 后文档自动更新，不会再与代码脱节。本文说明入口、用法与开关。

## 一、访问入口

| 入口         | 地址                                          | 说明                                                             |
|--------------|-----------------------------------------------|------------------------------------------------------------------|
| 网关聚合入口 | `http://localhost:9090/swagger-ui/index.html` | 一个页面查看已配置的服务，右上角下拉框切换分组                   |
| 认证服务     | `http://localhost:9094/swagger-ui/index.html` | 直连查看                                                         |
| 订单服务     | `http://localhost:9091/swagger-ui/index.html` | 直连查看                                                         |
| 用户服务     | `http://localhost:9092/swagger-ui/index.html` | 直连查看                                                         |
| 商品服务     | `http://localhost:9093/swagger-ui/index.html` | 直连查看                                                         |
| 支付服务     | `http://localhost:9101/swagger-ui/index.html` | 直连查看                                                         |
| 购物车服务   | `http://localhost:9103/swagger-ui/index.html` | 七个业务接口：增删改查、核价与下单后快照清理，示例见 CART_API.md |
| 优惠券服务   | `http://localhost:9113/swagger-ui/index.html` | 学生领券、我的券、平台券管理；代码端口配置完成后可直连           |

2026-10-17 新增购物车 Swagger 分组。本优惠券实现新增 `/api/coupons/v3/api-docs` 文档路由和聚合项；仓库 Nacos
配置尚需按当前环境发布，旧静态 Postman 导出不包含优惠券服务，联调时请从运行中的网关实时导出。

> 无论从聚合页还是直连页点 "Try it out"，请求都会发往网关 `http://localhost:9090`（由 `springdoc.gateway-base-url` +
> `springdoc.gateway-path` 决定），因此调用前需保证网关已启动。

## 二、鉴权

- 需登录的业务接口都要求请求头 `Authorization: Bearer <Access Token>`。
- 在 Swagger UI 右上角点 **Authorize**，填入登录接口返回的 Access Token（ **不要**手写 `Bearer` 前缀，UI 会自动补）。
- 免登录接口：`/api/auth/login`、`/api/auth/register`、`/api/auth/refresh`。

## 三、导入 Postman

仓库已放好可直接导入的文件（Postman 原生支持导入 OpenAPI 3）：

- [order-system-cloud.gateway.openapi.json](file:///e:/order_system_cloud/docs/postman/order-system-cloud.gateway.openapi.json)：
  **推荐**。5 个服务合并为一份，`baseUrl` 已设为 `http://localhost:9090`，接口按「服务 · 分组」归档，覆盖全部经网关可访问的对外接口。
-
单服务文件（[auth-service](file:///e:/order_system_cloud/docs/postman/auth-service.openapi.json) / [user-service](file:///e:/order_system_cloud/docs/postman/user-service.openapi.json) / [order-service](file:///e:/order_system_cloud/docs/postman/order-service.openapi.json) / [product-service](file:///e:/order_system_cloud/docs/postman/product-service.openapi.json) / [payment-service](file:///e:/order_system_cloud/docs/postman/payment-service.openapi.json)
的 `.openapi.json`）：保留该服务 **全部**接口（含 `/internal/**`、`/mock/**`），供直连其端口调试。

导入方式：Postman → **Import** → 选择上述 JSON。导入后先调「认证服务 · 认证接口」的登录接口获取 Access Token，填到集合
Authorization 的 Bearer 中。

也可以实时导出：打开 `http://localhost:9090/api/{svc}/v3/api-docs`（`{svc}` 取 `auth` / `users` / `orders` / `products` /
`payments` / `coupons`）保存 JSON；或直连 `http://localhost:{port}/v3/api-docs`。

> 地址约定：网关路由使用 `StripPrefix=1`，只剥离 `/api` 一段，因此对外地址 = `http://localhost:9090/api` + 各服务自身路径。例如学生优惠券的
> `/coupons/claimable` 对外为 `http://localhost:9090/api/coupons/claimable`。

优惠券学生接口仅允许 CUSTOMER；`/coupons/admin/templates/**` 还要求 GENERAL_MANAGER 及平台数据范围。`/internal/coupons/**`
使用服务间共享令牌，不配置网关业务路由。

## 四、开关

文档能力默认开启。生产环境通过环境变量关闭：

```bash
SWAGGER_ENABLED=false
```

关闭后 `/v3/api-docs` 与 `/swagger-ui/**` 返回 404。该开关对各业务服务与网关同时生效，无需改代码。

## 五、为什么 `/internal/**`、`/mock/**` 不在网关文档里

`/internal/**`（服务间内部调用）与 `/mock/**`（模拟收银台，仅 dev）只允许直连对应服务端口访问：网关 **没有**
为它们配置路由，聚合文档的分组里也不含它们。

需要查看或调试时：

- 直连服务端口，如 `http://localhost:9101/swagger-ui/index.html`，可看到"内部接口（服务间调用）"分组；
- 内部接口还需携带共享密钥请求头 `X-Internal-Token`。

## 六、实现位置

-
共享文档配置：[OpenApiDocumentationConfig.java](file:///e:/order_system_cloud/common-web/src/main/java/com/hbue/ordering/common/web/docs/OpenApiDocumentationConfig.java)
- 网关文档路由：Nacos 配置 `gateway-service.yaml`
  （仓库镜像 [gateway-service.yaml](file:///e:/order_system_cloud/docs/nacos/gateway-service.yaml)）
- 网关聚合列表：[application.yml](file:///e:/order_system_cloud/gateway-service/src/main/resources/application.yml) 的
  `springdoc.swagger-ui.urls`
- 版本管理：[pom.xml](file:///e:/order_system_cloud/pom.xml) 的 `springdoc-openapi-bom`

## 菜品规格管理与核价（2026-11-17）

规格由独立Vue管理端消费，uni-app只做学生选择。以下路径为商品服务路径；经Gateway调用管理接口时在前面加 `/api`。

| 方法与路径                                                | 权限及行为                                                                   |
|-----------------------------------------------------------|------------------------------------------------------------------------------|
| `GET /products/admin/products/{productId}/specifications` | `STALL_MANAGER/RESTAURANT_MANAGER` JWT；校验所属窗口数据范围，返回启用组数组 |
| `PUT /products/admin/products/{productId}/specifications` | 同上；请求包含完整 `groups` 数组，省略的原配置软停用，空数组清除全部         |
| `GET /products/windows/{windowId}/menu`                   | 原学生菜单权限；每个菜品新增 `specificationGroups` 数组，无规格为 `[]`       |
| `POST /internal/products/quote`                           | 沿用CUSTOMER JWT透传鉴权；支持同菜多规格逐行核价，不接受客户端金额           |

管理PUT示例（Postman的Bearer Token使用有该窗口权限的店主/餐厅经理JWT）：

```http
PUT {{gatewayBaseUrl}}/api/products/admin/products/101/specifications
Authorization: Bearer {{managerAccessToken}}
Content-Type: application/json

{
  "groups": [
    {
      "name": "份量",
      "required": true,
      "sortOrder": 0,
      "options": [
        { "name": "标准份", "additionalPrice": 0.00, "sortOrder": 0 },
        { "name": "大份", "additionalPrice": 3.00, "sortOrder": 1 }
      ]
    }
  ]
}
```

GET/PUT成功时 `data` 为如下数组（示例编号以实际返回值为准）；编辑时必须带回已有的 `groupId` 与 `optionId`
，无编号代表新建，不接受跨商品或跨组编号：

```json
[
  {
    "groupId": 11,
    "name": "份量",
    "required": true,
    "sortOrder": 0,
    "options": [
      { "optionId": 21, "name": "标准份", "additionalPrice": 0.00, "sortOrder": 0 },
      { "optionId": 22, "name": "大份", "additionalPrice": 3.00, "sortOrder": 1 }
    ]
  }
]
```

组数最多10，每组1至20项；名称非空且最多50字符，同菜组名、同组选项名唯一。排序非负，选项加价非负、最多8位整数与2位小数；必选组至少含一个零加价选项。校验失败返回400，启用名称数据库唯一键冲突返回409，数据范围越权返回403。清除配置使用
`{ "groups": [] }`，不物理删除记录。

内部核价Postman请求体示例（请求头使用原调用链透传的CUSTOMER Bearer JWT；该路径不经Gateway公开）：

```json
{
  "windowId": 3,
  "items": [
    { "productId": 101, "selectedOptionIds": [22] },
    { "productId": 101, "selectedOptionIds": [21] }
  ]
}
```

单行响应含 `productId/productCode/productName/price/selectionKey/selectedOptionIds/specificationText`。例如基础价12元、大份加3元返回
`price:15.00`、`selectionKey:"22"`、`selectedOptionIds:[22]`、`specificationText:"份量：大份"`。无选择返回 `base/[]/""`
。同菜不同组合允许分行，同菜同组合重复、重复选项、跨菜品选项、已停用选项、同组选两项和缺失必选组均返回400；规格错误整体拒绝，不自动代选。窗口停用返回
`windowActive:false`；不可售菜品沿用原核价协议，从 `products` 结果中省略。

兼容旧请求 `{ "windowId": 3, "productIds": [101] }`
，其语义为无规格选择；新增必选规格后旧请求会因缺少选择被拒绝。新旧字段只能提交一个非空列表，每次最多100行，选择ID最多10个，服务端排序ID后用短横线生成稳定键。所有金额来自商品服务数据库，菜单只供预览，订单应保存规格文字和价格快照。

## 管理端账号目录与数据范围候选（2026-11-28）

新增前已核对：现有 `/api/users/{userUuid}/role`、`/status`、`/scopes` 只接受已知道用户 UUID，
没有任何账号列表或检索能力；本组接口补齐“先找到用户再操作”的前置步骤，不重复既有写接口。
经 Gateway 调用时，路径前加 `/api`。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /users/admin/directory?keyword&roleCode&status&cursor&size` | 仅 `SYSTEM_ADMIN`；按用户名/邮箱/完整用户号模糊检索，可按角色、状态过滤，游标分页 |
| `GET /users/admin/scope-candidates?keyword&cursor&size` | `RESTAURANT_MANAGER`、`GENERAL_MANAGER`；总经理检索全平台，经理只检索已在本餐厅或其档口范围内的账号 |
| `GET /internal/windows/ids?restaurantIds=1,2` | 内部共享密钥；仅供 user-service 把经理的餐厅范围展开为档口集合，不经 Gateway 公开 |

分页响应统一为：

```json
{
  "items": [
    {
      "userUuid": "9f1c...",
      "userNo": "1234567890",
      "username": "档口小李",
      "roleCode": "STALL_MANAGER",
      "status": 1,
      "email": "li***@example.com",
      "emailVerified": true,
      "createdAt": "2026-11-01T09:30:00"
    }
  ],
  "nextCursor": "1024",
  "hasMore": true
}
```

约定：

- `size` 默认 20，服务端限制在 1～50；`cursor` 只接受上一页 `nextCursor` 的十进制字符串，非法游标返回 400。
- 切换 `keyword`、`roleCode`、`status` 后必须丢弃旧游标并从第一页重新读取。
- 邮箱始终脱敏返回；系统管理员需要完整邮箱时应走账号本人流程，不在管理目录暴露。
- 角色编码只接受 `RoleCode` 中的值，非法值返回 400。
- 经理的候选口径为“已持有本餐厅（含展开后的档口）范围”，避免借检索枚举全平台账号；首次给新员工授予范围由总经理完成。
- product-service 不可用时候选接口返回 503，不返回未经范围收敛的数据。

## 账号目录导出与批量导入（2026-12-04）

仅 `SYSTEM_ADMIN`。经 Gateway 调用时，路径前加 `/api`。导入只更新已有账号的角色与状态，
不创建账号、不修改数据范围；数据范围仍走 `/users/{userUuid}/scopes`，由业务管理角色操作。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /users/admin/directory/export?keyword&roleCode&status` | 与目录列表同一套筛选与脱敏规则，返回 `text/csv;charset=UTF-8`；超过 5000 条返回 409；审计 `ACCOUNT_EXPORT` |
| `POST /users/admin/directory/export` | 请求体 `{ "userUuids": ["..."] }`；按勾选账号导出账号信息，邮箱仍脱敏，按勾选顺序输出；超过 5000 个账号返回 409，勾选账号已注销时返回 400；审计 `ACCOUNT_EXPORT` |
| `POST /users/admin/ledger/export` | 同一请求体；按勾选账号导出余额流水，最多 200 个账号，总行数超过 5000 返回 409；审计 `ACCOUNT_LEDGER_EXPORT` |
| `POST /users/admin/directory/import/preview` | 请求体 `{ "csv": "..." }`；解析并逐行匹配校验，不写库；返回逐行结果 |
| `POST /users/admin/directory/import` | 同一请求体；重新校验后逐行执行；存在任一错误行时整份不执行并返回 400；审计 `ACCOUNT_IMPORT` |

导出 CSV 带 UTF-8 BOM、CRLF 行尾、所有单元格加引号；表头为
`用户号,用户名,邮箱,角色编码,状态,封禁截止时间,邮箱已验证,注册时间`。邮箱仍为脱敏值，
导入不能用脱敏邮箱回写，必须使用用户号（也接受用户名或完整邮箱）。

流水导出使用同一编码规则，表头为
`用户号,用户名,变动类型,金额,变动后余额,业务类型,业务单据号,原支付单号,备注,记账时间`；
变动类型输出中文（充值/消费/退款/注销清零），同一账号内按记账先后排列，账号之间按勾选顺序排列。
流水导出必须逐个勾选账号，不提供按筛选条件导出全平台流水。

导入表头按名称识别，不依赖列序；必须包含「用户号」，且「角色编码」「状态」至少一列。
状态接受 `启用`/`封禁` 或 `1`/`0`；封禁截止时间支持 ISO 与 `yyyy-MM-dd HH:mm[:ss]`、
`yyyy/M/d H:mm[:ss]`，只给日期时按当天 23:59:59 处理。单次最多 500 行，CSV 全文最多 256000 字符。

逐行结果响应：

```json
{
  "total": 2,
  "validCount": 1,
  "changeCount": 1,
  "errorCount": 1,
  "appliedCount": 0,
  "rows": [
    {
      "line": 2,
      "identifier": "1234567890",
      "username": "档口小李",
      "currentRoleCode": "CUSTOMER",
      "currentStatusLabel": "启用",
      "targetRoleCode": "STALL_MANAGER",
      "targetStatusLabel": null,
      "matched": true,
      "changed": true,
      "applied": false,
      "errors": []
    },
    {
      "line": 3,
      "identifier": "0987654321",
      "username": null,
      "currentRoleCode": null,
      "currentStatusLabel": null,
      "targetRoleCode": null,
      "targetStatusLabel": "封禁",
      "matched": false,
      "changed": false,
      "applied": false,
      "errors": ["未找到匹配账号；批量导入只更新已有账号"]
    }
  ]
}
```

逐行规则：

- 同一标识匹配到多条账号、不同标识指向同一账号、指向本人、已注销或注销处理中的账号均判错。
- 角色变更要求最终状态为启用；封禁状态同时改角色判错。已封禁账号调整截止时间需先解封再重新封禁。
- 禁止封禁最后一个启用的系统管理员；该保护与单条 `/status` 接口一致，并在同一文件内模拟连续封禁。
- 执行顺序为先状态、后角色；执行期被服务层拒绝的行只标记该行，其余行继续（无跨行事务）。

## 邀请开通账号与激活（2026-12-04）

补上「初始账号只有引导脚本、没有管理入口」的缺口。开通方只填用户名、邮箱与角色，
**不设定密码**：账号创建后处于「启用但邮箱未验证」状态，系统写入一个无明文的随机哈希；
随后签发一次性开通链接，**直接返回给管理员复制转交，不发送邮件**。被邀请人打开链接，
在管理端 `/activate` 页自行设置密码，激活成功同时标记邮箱已验证。
首个系统管理员仍只能由 `UserBootstrapRunner` 产生，否则无人可登录管理端；
此流程只开通运营角色，学生账号仍由本人手机端邮箱自助注册。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `POST /users/admin/accounts` | 仅 `SYSTEM_ADMIN`；请求体 `{ "username": "...", "email": "...", "roleCode": "RESTAURANT_MANAGER" }`；只接受运营角色，`CUSTOMER` 返回 400；用户名按昵称清洗口径校验并与黑名单/处置标记互斥；用户名或邮箱重复返回 409；账号落库后签发开通链接并放入响应字段 `inviteLink`；链接生成失败（如激活页地址未配置）不回滚账号，`inviteLink=null`；不发送邮件；审计 `ACCOUNT_CREATE` |
| `POST /users/admin/accounts/{userUuid}/activation/resend` | 仅 `SYSTEM_ADMIN`；只对「启用、未删除、邮箱未验证」的账号生效，其余返回 404；重新生成并直接返回最新链接（响应体为链接字符串），旧链接立即作废；不发送邮件；审计 `ACCOUNT_ACTIVATION_RESEND` |
| `POST /auth/account-activation/verify` | 匿名（网关与认证服务白名单）；仅兼容历史验证码邮件，请求体 `{ "email": "...", "code": "123456" }`；校验通过返回 `{ "token": "<64 位 hex>", "expiresIn": 300 }`；验证码 10 分钟有效、错 5 次作废；新开通与重发都不再生成验证码；按来源 IP 限流 30 次/10 分钟 |
| `POST /auth/account-activation/confirm` | 匿名；请求体 `{ "token": "...", "newPassword": "..." }`，凭据来自开通链接或历史验证码换取；密码 6–64 字符且 UTF-8 不超过 72 字节；凭据一次性消费，开通链接凭据 72 小时有效；成功后写入密码哈希、标记邮箱已验证并递增 `credential_version`；按来源 IP 限流 20 次/10 分钟 |

实现约定：

- 链接凭据（32 字节 hex）只以 HMAC 摘要存 Redis，明文只出现在返回给管理员的链接里；
  每个账号只保留最近一次签发的链接指针（同样存摘要），重新生成时删除上一枚凭据，
  同一账号始终至多一条有效链接。
- 开通链接 72 小时有效；历史验证码换取的凭据仍为 5 分钟，只够完成「校验 → 设密」两步。
  激活流程使用独立的 `account-activation` 前缀，与密码找回的凭据互不通用。
- 激活接口只存在于认证服务，由它按 IP 限流后经内部令牌转给用户服务；用户服务不按来源 IP 限流，
  避免同一请求被两层限流重复计数。
- 确认激活的更新条件包含邮箱、`credential_version` 与 `email_verified_at IS NULL`：
  重复提交、旧链接或并发激活都返回「账号已激活或状态已变化」，不会二次改写密码。
- 链接生成失败（如 `ACCOUNT_ACTIVATION_LINK_URL` 未配置）不会撤销账号；创建响应里
  `inviteLink=null`，管理端在结果弹窗与账号行菜单里可重新生成，避免「重试开通又提示邮箱已占用」。
- 邀请开通只解决「管理员发起、本人设密」；管理员代设或代重置他人密码仍然不做。
- 部署时必须配置 `ACCOUNT_ACTIVATION_LINK_URL`，指向管理端 `/activate` 页的公网地址；
  未配置时创建接口仍返回 200 但 `inviteLink=null`，重发接口返回 503。

## 管理端账号余额与流水查询（2026-12-04）

仅 `SYSTEM_ADMIN`。只按单个账号查询，不提供列表级余额或全平台流水检索：
账号目录是身份治理入口，给它加余额列或允许批量返回余额，等于把目录变相做成
全体学生的资金台账。管理员对具体账号核对申诉与退款时，余额之外还要能把这笔钱
怎么进出的流水看全，因此流水也按同一账号单独分页提供。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /users/admin/accounts/{userUuid}/balance` | 仅 `SYSTEM_ADMIN`；按对外用户标识定位账号，返回 `{ "balance": 128.50, "payPasswordSet": true }`；只读、不记审计；封禁中的账号同样可查；标识格式错误返回 400，已注销或不存在返回 404 |
| `GET /users/admin/accounts/{userUuid}/balance/records?type&beforeId&limit` | 仅 `SYSTEM_ADMIN`；按同一账号倒序返回余额流水，`type` 可选 `RECHARGE`/`PAY`/`REFUND`/`WRITE_OFF`，`beforeId` 为上一页最后一条的 `recordId`，`limit` 默认 20、上限 50；只读、不记审计；封禁账号同样可查 |

流水响应结构：

```json
{
  "items": [
    {
      "recordId": 4521,
      "changeType": "PAY",
      "amount": 12.50,
      "balanceAfter": 128.50,
      "bizType": "PAYMENT",
      "bizRef": "PAY202612040001",
      "originalBizRef": null,
      "remark": "订单支付",
      "createdAt": "2026-12-04T11:20:33"
    }
  ],
  "nextCursor": 4521,
  "hasMore": true
}
```

实现约定：

- 余额与流水分别使用独立的 `AdminUserBalanceVO`、`AdminBalanceRecordVO`，不复用客户端的「我的余额」契约。
- 余额响应只有当前余额与支付密码是否设置，不含支付密码哈希；流水单独分页，金额恒为正数，
  收支方向由 `changeType` 决定（`RECHARGE`/`REFUND` 入账，`PAY`/`WRITE_OFF` 出账）。
- 管理端流水额外返回 `bizType` 与 `originalBizRef`：只看单号无法判断这笔钱来自充值、支付还是退款，
  退款也需要与原支付单对上。
- 流水按 `record_id` 倒序游标翻页，`nextCursor` 为当前页最后一条的 `recordId`；`hasMore=false` 时
  `nextCursor` 为 `null`。不使用偏移量，避免翻页期间新增流水导致重复或漏行。
- 活跃账号的流水是充值、消费、退款三类；`WRITE_OFF`（注销清零）只在账号注销归档时产生，
  而已注销账号本身返回 404，因此该类型主要保留给记账类型全集与前端标签映射。
- 未知 `type`、`limit` 越界或 `beforeId` 非正数一律返回 400，不静默返回空列表，避免拼错类型被误读为「没有流水」。
- 只排除已注销账号；封禁中的账号仍可查询，处理申诉与退款核对时正需要看到这类账号。
- 余额与流水属于业务数据，不进入账号目录响应、导出 CSV 或批量导入。

## 管理端代为注销账号（2026-12-04）

仅 `SYSTEM_ADMIN`。用于账号持有人无法自行注销（无法登录、无法完成邮箱验证、需要人工协助）的场景，
复用学生端同一套状态机：提交后进入 72 小时冷静期，期间可撤销，到期复核订单、退款、工单与余额后
匿名化并清零余额。与本人流程的差别只有两点：不要求邮箱验证码，以及禁止注销本人和最后一个启用的
系统管理员。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `POST /users/admin/accounts/{userUuid}/deletion` | 仅 `SYSTEM_ADMIN`；返回 `{ "effectiveAt": "2026-12-07T10:00:00" }`；目标须为启用账号，申请已存在时返回原生效时间不重置冷静期；本人返回 403，封禁账号、存在未结订单/退款/工单、余额超限或最后一个启用系统管理员返回 409；审计 `ACCOUNT_DELETION_ADMIN_INITIATE` |
| `DELETE /users/admin/accounts/{userUuid}/deletion` | 仅 `SYSTEM_ADMIN`；撤销待生效申请，无申请时幂等成功，已生效返回 409；不改变账号状态，旧令牌不恢复；审计 `ACCOUNT_DELETION_ADMIN_CANCEL` |

实现约定：

- 发起注销会递增 `credential_version`，目标账号的访问令牌在下一次请求即被资源服务按版本拒绝，
  刷新令牌也无法续期；管理员没有目标的访问令牌 `jti`，因此不写黑名单也能立即失效。
- 冷静期内的账号不允许再封禁（手动封禁与升级制自动封禁都会被拒绝或降级为警告）：
  到期任务要求账号仍为启用状态，封禁会让申请永远停在待生效。
- 到期处理前再次检查剩余系统管理员；若目标此时成为唯一可用管理员，撤销注销并邮件通知，
  而不是匿名化后让平台无人可管理。
- 账号目录响应新增 `deletionEffectiveAt`，管理端据此展示「注销中」并提供撤销入口；已注销账号
  不进入目录（`deleted_at` 非空），因此该字段只在冷静期内非空。

## 订单队列与经营报表（2026-11-30）

订单队列由订单服务提供；销售流水与营业额统计统一由统计服务负责，订单服务只发布已支付事实。
统计库 `statistics_sales_events` 已通过 V3 迁移增加 `payable_amount` 金额快照，并从订单库回填历史数据，
因此经营报表在统计服务按本地事实聚合，不再跨库读取订单表。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /orders/admin/queue?windowId&status&cursor&limit` | `STALL_MANAGER`、`RESTAURANT_MANAGER`；按档口游标分页，档口必须在其数据范围内 |
| `GET /statistics/admin/sales-report?windowId&restaurantId&bucket&from&to` | `STALL_MANAGER`、`RESTAURANT_MANAGER`、`GENERAL_MANAGER`；统计服务按范围聚合已支付事实 |
| `GET /statistics/admin/overview?windowId&restaurantId&bucket&compare&topLimit&from&to` | 同上；首页轻量概览，只返回标量、趋势、销售额前 N 档口与环比标量，`compare` 仅支持 `PREVIOUS`，`topLimit` 1-20 默认 8 |
| `GET /statistics/admin/sales-report/export?windowId&restaurantId&bucket&compare&from&to` | 同上；参数同 `sales-report`，返回 UTF-8 BOM 的 CSV 附件，文件名由服务端区间时间生成 |
| `GET /statistics/admin/product-ranking?windowId&restaurantId&limit&sort&from&to` | 同上；菜品销量排行，`sort=quantity`（默认，按份数）或 `amount`（按明细行金额合计），`limit` 1-100 默认 20，实时区间上限 366 天（预聚合覆盖时放宽至 1096 天）；条目含 `grossAmount`，响应含 `amountComplete` |
| `GET /statistics/admin/hourly-distribution?windowId&restaurantId&from&to` | 同上；0-23 小时与早餐/午餐/晚餐/其他时段分布，实时区间上限 366 天（预聚合覆盖时放宽至 1096 天） |
| `GET /statistics/admin/channel-distribution?windowId&restaurantId&from&to` | 同上；支付渠道分布，返回各渠道 `orderCount`/`grossAmount`/`paidQuantity`/`share`（销售额占比，两位小数），无渠道记录归 `UNKNOWN`，实时区间上限 366 天（预聚合覆盖时放宽至 1096 天） |

队列状态取值：`all`、`active`、`paid`、`preparing`、`waiting`、`completed`、`cancelled`，
对应服务端白名单映射，未知值返回 400。`limit` 默认 20、上限 50；`cursor` 必须是该档口
订单主键的十进制字符串，否则返回 400 或 404。

报表约定：

- `from`、`to` 使用 ISO 日期时间，区间为左闭右开；`to` 必须晚于 `from`。
- 跨度上限随趋势粒度 `bucket` 分级，超出返回 400：

  | `bucket` | 时间键格式 | 上限 | 最多点数 |
  | --- | --- | --- | --- |
  | `HOUR` | `2026-11-30 09` | 7 天 | 168 |
  | `DAY` | `2026-11-30` | 92 天 | 92 |
  | `WEEK` | `2026-W49` | 366 天 | 53 |
  | `MONTH` | `2026-11` | 1096 天 | 36 |
  | `YEAR` | `2026` | 3650 天 | 10 |

  上限按响应的趋势点数统筹，所以经营统计页的日、周、月、季度、年五种视图都是一次请求。
  以上为**未覆盖预聚合**时的实时上限；当请求区间为整天零点且落在日/月预聚合已物化范围内时（P3），
  上限放宽为：固定区间 1096 天；趋势 `HOUR` 31 天、`DAY` 366 天、`WEEK` 1096 天、`MONTH` 3650 天、`YEAR` 7300 天。
  是否覆盖由服务端按预聚合元数据判断，前端无需区分；超出仍按实际生效上限返回 400。
- `bucket` 缺省为 `DAY`，大小写不敏感，其他值返回 400。
- `compare` 让服务端在同一响应里附带对比基期：`PREVIOUS` 取等长的上一个周期（如本月 1–15 日
  对应上月 1–15 日），`YEAR` 取去年同期，`BOTH` 两者都要，`NONE` 或不传表示不返回对比。
  基期复用同一档口范围与同一聚合口径，结果放在 `comparisons` 数组中，字段与主报表一致。
- `restaurantId` 通过档口归属收窄范围；食堂不在账号范围内时返回 404，不泄露其他范围的信息。
- 统计口径以首次支付时间 `paid_at` 落入区间为准，退款不冲减销售额与份数。
- 退款与净额（P2）：`sales-report` 及对比基期新增 `refundAmount`（区间内完成退款金额）、`refundOrderCount`（区间内发生退款的订单数，按订单去重）、`netAmount = grossAmount − refundAmount`；`windows[]`、`restaurants[]` 追加 `refundAmount` 与 `netAmount`。退款按退款完成时间 `refunded_at` 落入区间，不回溯冲减原支付区间，跨期退款可能使净额为负；CSV 导出的汇总区与档口明细区同步包含退款金额/净额列。
- 菜品排行的 `sort=amount` 按明细行金额合计降序（`grossAmount DESC, paidQuantity DESC, productId ASC, windowId ASC`）；历史明细缺少行金额时不计入金额合计，响应 `amountComplete=false` 提示不完整，`sort` 取其他值返回 400。
- `sales-report` 与对比基期新增 `restaurants` 数组（服务端按档口归属归组的食堂汇总，
  `restaurantId` 为 null 表示档口暂无食堂归属），食堂名称通过商品服务内部接口
  `GET /internal/restaurants/names` 补全，失败时名称缺省不影响数值；`trend` 每个点新增
  `paidQuantity`，由独立份数查询合并，避免与金额查询连接后翻倍。
- 菜品排行与时段分布没有趋势粒度，区间上限固定 366 天；`from >= to`、越界条数、非法粒度均返回 400。
- 导出与查询同权限、同范围、同参数；CSV 文本做转义与公式注入防护，失败返回标准 JSON 错误。
- 导出频次与审计（P3）：`sales-report/export` 按操作者固定窗口限制频次（默认 600 秒内 10 次），超限返回 429 `COMMON_429`「导出过于频繁，请稍后再试」；每次导出无论成功失败均记录管理审计，动作 `REPORT_EXPORT`、目标类型 `STATISTICS_REPORT`、目标 ID 为 `from~to`，快照含区间、粒度、对比项、范围参数与字节数/错误码。
- 报表短时缓存（P3）：`sales-report`、`overview`、`product-ranking`、`hourly-distribution`、`channel-distribution` 默认缓存 60 秒，键由「范围指纹 + 区间 + 粒度/排序等参数 + 全局版本」构成；支付/退款投影提交、预聚合重建与对账修复会递增版本使缓存失效。缓存故障时自动回源数据库，不改变响应结构与口径。
- 统计口径（字段定义、时间归属、退款口径、餐次划分、权限与范围、预聚合与缓存约定）以 `docs/services/statistics/STATISTICS_CALIBER.md` 为准。
- 新增统计端点均复用 `StatisticsScopeResolver`，范围解析失败返回 503，不退化为全平台。
- `windowId` 可省略：省略时全平台范围统计全部档口，餐厅范围展开为下属档口，档口范围只统计直接授权档口。
- 指定 `windowId` 但不在操作者范围时返回 404，不区分“无权限”与“不存在”。
- 金额、订单数、份数与客单价均由统计服务聚合；前端只做展示，不得用订单明细重算。
- 统计服务无法确认数据范围时返回 503，不返回未经范围收敛的数据。
- 档口名称批量补全失败时返回 `windowName: null`，不影响金额数据。

```json
{
  "from": "2026-11-01T00:00:00",
  "to": "2026-11-08T00:00:00",
  "windowId": 9,
  "orderCount": 128,
  "grossAmount": 4623.50,
  "averageOrderAmount": 36.12,
  "paidQuantity": 271,
  "windows": [
    {
      "windowId": 9,
      "windowName": "三楼自选窗口",
      "orderCount": 128,
      "grossAmount": 4623.50,
      "paidQuantity": 271
    }
  ]
}
```

内部接口 `GET /internal/windows/ids?restaurantIds=1,2` 同时服务于账号范围候选与经营报表的
餐厅范围展开，只返回档口主键，必须携带 `X-Internal-Token`。

## 管理端系统日志与审计上报（2026-11-30，2026-12-01 拆分至 audit-service）

审计流水存放于独立库 `audit_db.management_audit_log`，由 `audit-service` 统一写入与查询；
各业务服务只负责产生事件，不直连该库。审计的消费与查询已从 `statistics-service` 拆出，
`statistics-service` 只剩 `statistics_db` 一个数据源。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /api/audit/admin/logs?from&to&actorUserId&action&targetType&targetId&outcome&keyword&page&size` | 仅 `SYSTEM_ADMIN`；按发生时间倒序分页，`size` 默认 20、上限 200；网关剥掉 `/api` 后转发到 `audit-service` 的 `/audit/admin/logs` |

没有外部可见的写入接口：审计事件只从 `audit-events-v1` 主题进来，生产侧是本平台各服务，
消费侧只有 `audit-service`（消费组 `audit-v1`）。

写入链路：

1. 管理端写接口标注 `@Audited(action, targetType, targetId)`，由 `AuditAspect` 自动采集操作者
   （`SecurityContextHolder` 中的 JWT subject）、成功/失败、错误码、请求标识、IP 与 User-Agent；
   注解表达不了的场景（跨方法状态迁移、失败补记）仍可直接调 `ManagementAuditLogger.record(...)`。
2. 同一次调用写两路：`AUDIT` 日志通道（logback 分流到 `logs/audit/<服务名>-audit.log`），
   以及交给 `AuditPublisher` 发到 `auditEvents-out-0` 输出绑定（RocketMQ，主题 `audit-events-v1`）。
3. `audit-service` 的 `auditLogIngest` 消费后写 `audit_db`；写库失败异常交回 Binder，
   由 Broker 重投，重复消息靠 `event_id` 唯一索引跳过。
4. 投递失败不重试、不落兜底文件：`AUDIT` 通道会写一条 `audit-undelivered {事件JSON}` 保留完整事实，
   运维告警单独走 `AUDIT_TRANSPORT` 通道。

约定：

- `from`、`to` 使用 ISO 日期时间，`from` 含、`to` 不含；均可省略。
- `outcome` 只接受 `SUCCESS` / `FAILURE`，其他值返回空结果而非报错。
- `keyword` 在 `action`、`service_name`、`target_type`、`target_id`、`actor_role` 上做模糊匹配，
  输入里的 `%` 与 `_` 会被转义，不会被当成通配符。
- 幂等键是 `event_id`，重复投递命中唯一索引后静默跳过，不会覆盖既有行的任何字段。
- 接口与数据库账号都没有修改、删除能力；`audit_writer` 只授 `INSERT` / `SELECT`。
- 审计查询不对总经理开放。若需要「本档口被谁改过」这类窄口径视图，应另建业务变更记录，
  不要放宽本接口。

响应示例：

```json
{
  "records": [
    {
      "auditId": 128,
      "eventId": "user-service:5f3a1c7e-...",
      "requestId": "b2d9f0c4a1e84b7c",
      "occurredAt": "2026-11-30T17:12:41.882",
      "serviceName": "user-service",
      "actorUserId": 3,
      "actorRole": "SYSTEM_ADMIN",
      "action": "USER_ROLE_CHANGE",
      "targetType": "USER",
      "targetId": "12",
      "outcome": "SUCCESS",
      "errorCode": null,
      "beforeState": "{\"roleCode\":\"CUSTOMER\"}",
      "afterState": "{\"roleCode\":\"RESTAURANT_MANAGER\"}",
      "clientIp": "10.20.3.51",
      "userAgent": "Mozilla/5.0 ..."
    }
  ],
  "total": 431,
  "page": 1,
  "size": 20
}
```

## 餐厅门面图片绑定（2026-11-28）

新增前已核对：档口与菜品均有图片绑定入口，餐厅只有随 `PUT /products/admin/restaurants/{id}`
全量更新的 `imageFileKey` 字段，没有独立绑定入口；前端此前也没有餐厅图片上传控件。
新增：

| 方法与路径 | 权限及行为 |
| --- | --- |
| `PUT /products/admin/restaurants/{restaurantId}/image` | 餐厅经理、总经理；请求体 `{ "fileKey": "32位文件键" }`，只更新图片列 |

约定：

- 文件必须由当前操作者先以 `bizType=RESTAURANT_IMAGE` 调用 `POST /files/upload`，
  服务端会校验上传者与业务类型，越权或文件不存在按 403/404 处理。
- 接口只更新 `image_file_key`，不覆盖名称、位置、电话、公告与排序；清空图片仍走全量更新。
- 前端绑定失败时删除本次新上传文件；网络结果不确定时先重读实体，避免误删已生效图片。

## 图片黑名单（2026-12-04）

系统管理员的平台级图片治理入口。封禁以文件内容的 `object_key`（由 SHA-256 摘要派生）为键，
对**所有业务类型**同时生效：头像、评论图、档口 / 菜品 / 餐厅图片等只要共用同一份内容，
换文件键、换业务位重传同样被拦。全部接口仅 `SYSTEM_ADMIN` 可访问。

| 方法与路径 | 权限及行为 |
| --- | --- |
| `GET /api/files/admin/blacklist` | 系统管理员；游标分页检索黑名单记录 |
| `POST /api/files/admin/blacklist/ban` | 系统管理员；请求体 `{ "target": "...", "reason": "..." }`，手动拉黑 |
| `POST /api/files/admin/blacklist/{id}/revoke` | 系统管理员；无请求体，解封一条记录（幂等） |
| `GET /api/files/admin/blacklist/{id}/preview` | 系统管理员；以二进制流读取被封图片，用于辨认证据 |
| `GET /api/users/admin/accounts/brief?ids=1,2` | 系统管理员；批量解析账号展示名，供列表显示上传者与操作者 |

### 列表

查询参数：

| 参数 | 说明 |
| --- | --- |
| `keyword` | 匹配对象键、来源文件键或原始文件名，`%` / `_` 按字面量处理 |
| `bizType` | 业务类型精确筛选，最长 32 字符 |
| `status` | `1` 生效、`0` 已解封；缺省查全部，其它值返回 400 |
| `cursor` | 上一页返回的 `nextCursor`，首屏不传；格式非法返回 400 |
| `size` | 每页条数，缺省 20，最大 50 |

响应按 `id DESC` 排列：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "items": [
      {
        "id": 12,
        "objectKey": "ab/abcdef...0123.png",
        "sourceFileKey": "0123456789abcdef0123456789abcdef",
        "bizType": "AVATAR",
        "bizRef": "user:1001",
        "uploaderId": 1001,
        "originalName": "avatar.png",
        "contentType": "image/png",
        "fileSize": 20480,
        "reason": "违规头像",
        "operatorId": 1,
        "source": "ADMIN_MANUAL",
        "status": 1,
        "revokedBy": null,
        "revokedAt": null,
        "createdAt": "2026-12-04T10:00:00",
        "previewAvailable": true
      }
    ],
    "nextCursor": "12",
    "hasMore": false
  }
}
```

`source` 取值：`MODERATION`（账号页违规处置自动收录）、`ADMIN_MANUAL`（本页手动拉黑）。
`uploaderId` / `operatorId` / `revokedBy` 只回传用户 ID，展示名由管理端调用
`GET /api/users/admin/accounts/brief` 批量解析；用户服务短暂不可用时列表仍可浏览与解封。
`previewAvailable` 表示物理文件是否仍在，为 `false` 时前端不提供预览入口。

### 手动拉黑

`target` 支持四种形态，服务端按以下顺序识别：

1. 图片地址：`.../files/{32位文件键}` 或 `.../files/{32位文件键}/content`，忽略查询串与锚点；
2. 32 位十六进制文件键；
3. 64 位十六进制 SHA-256 摘要：反查最近一条文件记录；
4. 对象键：`{两位摘要前缀}/{64位摘要}.{扩展名}`。

无法识别的输入返回 400。只允许图片 MIME，非图片返回 400「只有图片可以加入图片黑名单」。
`reason` 可空，服务端按来源补占位文案并按 255 字符截断。

封禁行为：

- 命中已有生效记录时**幂等返回原记录**，不覆盖首次封禁证据；
- 命中已解封记录时重新置为生效并刷新证据快照；
- 来源文件键仅做逻辑删除，**物理文件保留为证据**，普通删除流程也不会回收仍在封禁中的内容；
- 写操作审计动作 `FILE_BLACKLIST_BAN`，快照记录请求体。

### 解封

无请求体。已解封记录重复调用直接成功，不覆盖首次解封人与时间。解封只恢复来源文件键的引用，
物理文件仍在且该行仍是逻辑删除状态时才恢复；其它共用同一内容的引用从未被删除，无需处理。
物理文件已丢失时解封仍然成功，只是无法再访问原图。审计动作 `FILE_BLACKLIST_REVOKE`。

### 预览

返回原始图片二进制流，`Content-Disposition: inline`，响应头固定
`Cache-Control: private, no-store` 与 `X-Content-Type-Options: nosniff`。物理文件不存在返回 404。
该接口必须携带令牌：被封内容在普通内容接口上统一 403，而 `<img>` 无法附加 Authorization 头，
管理端使用带令牌的二进制请求取流后在本地生成对象 URL。

### 全局拦截语义

- **上传**：`POST /files/upload` 在写入前按内容摘要判定，命中生效黑名单返回 403
  「该文件内容已被平台封禁，无法上传」；
- **读取**：`GET /files/{fileKey}/content` 在文件记录存在后再次判定，命中返回 403
  「该内容已被平台封禁，无法访问」。因此封禁前已散落在各业务表中的引用会立即失效，
  覆盖全部图片位，不依赖各业务服务逐个改代码。

已知瑕疵：图片此前以 `public, max-age=3600` 下发，浏览器本地缓存的有效副本可能持续到过期，
期间仍会从缓存显示；服务端判定本身已生效。

## 阶段 7 其余项评估结论（2026-11-28）

| 编号 | 结论 | 原因 |
| --- | --- | --- |
| B6 支付记录 | 暂不实施 | 支付库无窗口归属，按档口筛选需跨服务拼装订单事实；总经理全量支付流水涉及更多资金敏感字段，需单独设计脱敏与审计口径 |
| B7 库存概览 | 已实施（2026-12-30 更新） | 管理端菜品库存读取（店主/食堂经理）与店主库存调整已通过商品服务转发库存服务落地，见下节「管理端菜品库存管理」；仍不含库存流水查询页、库存告警与多规格组合库存 |
| B8 评价聚合队列 | 不新增 | 现有按档口分页评价接口已支持前端筛选未回复与低分评价，新增聚合接口会与评论服务重复 |

## 学生端收藏榜与收藏事件内部导出（2026-12-30）

### 学生端菜品收藏榜

- `GET /api/statistics/rankings/favorites?period=ALL|MONTH|WEEK&limit=50`
- 权限：`CUSTOMER`（未登录 401，非顾客 403）；网关转发至 `statistics-service`。
- `period` 缺省 `ALL`（当前净收藏总榜），`MONTH` 为本月新增收藏去重人数，`WEEK` 为本周（ISO 自然周）新增收藏去重人数；忽略大小写与首尾空白，非法值 400「榜单周期仅支持 ALL、MONTH 或 WEEK」。
- `limit` 缺省 50，范围 1-100，越界 400「榜单数量应在 1 到 100 之间」。
- 响应 `data`：`{period, periodKey, updatedAt, items:[{rank, productId, favoriteCount}]}`；`periodKey` 为 `ALLTIME` / `YYYY-MM` / `YYYY-Www`，`updatedAt` 为 UTC ISO 时间；只返回聚合人数与菜品编号，不含用户标识；无收藏返回 `items: []`。

### 用户服务收藏事件内部导出（仅服务间）

- `GET /internal/users/favorite-events?afterId=0&watermark=&limit=200`
- 仅直连 `user-service`，网关不路由；必须携带 `X-Internal-Token`，缺失或不匹配 401。
- 供 `statistics-service` 收藏榜历史回填使用：`afterId` 为上一页末条发件箱编号（首屏 0），`watermark` 首屏省略、后续原样传回，`limit` 1-500（默认 200）。
- 响应 `data`：`{watermark, items:[{id, userId, targetType, targetId, active, changedAt}], nextCursor, hasMore}`；含用户内部编号，只允许受信任内部服务消费，不得转发到学生端或管理端。

## 管理端菜品库存管理（2026-12-30）

### 管理端接口（product-service，经 Gateway 前缀 `/api`）

| 方法与路径 | 权限及行为 |
|---|---|
| `GET /products/admin/windows/{windowId}/stocks` | `STALL_MANAGER` / `RESTAURANT_MANAGER` JWT；先校验窗口数据范围，再转发库存服务，返回该档口全部菜品的库存视图（含未配置库存的菜品） |
| `PUT /products/admin/windows/{windowId}/products/{productId}/stock` | 仅 `STALL_MANAGER` JWT；校验窗口数据范围与菜品归属，透传操作者 ID 调用库存服务，审计动作 `STOCK_ADJUST`（目标类型 `PRODUCT`，目标为菜品 ID） |

调整请求体：

```json
{
  "mode": "SET",
  "quantity": 20,
  "reason": "午市补货",
  "requestId": "stock-7f1c2a"
}
```

- `mode`：`SET` 表示把可售数量设为 `quantity`（必须 ≥ 0，`0` 即售罄），`DELTA` 表示在当前可售数量上增减（正数补货、负数扣减，最终可售数量不得小于 0）。
- `quantity`：整数，范围 `[-1000000, 1000000]`；`reason` 可空，最多 255 字符，写入库存流水备注。
- `requestId`：非空、最多 64 字符，满足 `[A-Za-z0-9_-]{1,64}`，用于幂等；同一库存行相同 `requestId` 重复提交返回首次结果，不重复调整、不重复写流水。
- 返回 `ProductAdminStockVO`：`{productId, windowId, productName, saleStatus, stockId, totalQty, availableQty, configured}`；未配置库存时 `stockId` / `totalQty` / `availableQty` 为 `null`、`configured=false`。
- 未配置库存的菜品允许首次设置：以首次设置结果同时初始化 `total_qty` 与 `available_qty`，并写入一条 `change_qty=0` 的 `ADMIN_ADJUST` 基线流水；后续调整不改 `total_qty`，流水记录实际差值。
- 库存为 `0` 只表示售罄，不改变菜品上下架（`saleStatus`）状态；学生端收货与下单扣减契约不变，下次刷新读取生效库存。
- 跨窗口、非本窗口菜品、角色不符分别返回 403/404；库存服务不可用返回 `COMMON_503`；结果扣成负数或版本冲突返回对应业务错误码，管理端展示服务端原文。

### 库存服务内部接口（stock-service，网关不路由）

| 方法与路径 | 说明 |
|---|---|
| `PUT /internal/stocks/admin/windows/{windowId}/products/{productId}` | 仅服务间调用，必须携带 `X-Internal-Token`；请求体含 `mode`、`quantity`、`reason`、`requestId`、`operatorId`（由商品服务从 JWT 提取后透传）；返回调整后的 `StockVO` |

事务内以行锁串行化同一库存行调整并校验结果非负，写 `stock_flow`（`biz_type=ADMIN_ADJUST`、`biz_ref=requestId`、`operator_id`、`remark`）与 `stock_event_outbox`，提交后失效 Redis 快照；业务失败以 HTTP 200 + 业务码返回（如 `STOCK_CONFLICT`、`COMMON_409`、`COMMON_503`），由商品服务映射后再返回管理端。

## 管理端菜品评价与评价改删角色调整（2026-12-30）

### 管理端菜品评价列表（comment-service，经 Gateway 前缀 `/api`）

- `GET /comments/admin/products?windowId=&cursor=&limit=&score=&hasImages=`
- 权限：`RESTAURANT_MANAGER`、`GENERAL_MANAGER`。服务层再次校验经理角色并解析数据范围；店主、系统管理员、学生直接调用返回 403。
- `windowId` 可选：传入时先校验操作者范围，越范围 403；不传时按操作者可见档口集合过滤，总经理平台范围不限档口。餐厅经理的餐厅范围经商品服务 `/internal/windows/ids` 展开，展开失败返回 503 fail-closed。
- `cursor` 可选（评价 UUID，绑定当前范围与筛选条件，不匹配返回 400）；`limit` 默认 20、范围 1–50；`score` 仅支持 1 或 5；`hasImages=true` 仅查带图，存在 `has_images IS NULL` 历史记录时返回 503。
- 响应 `data`：`{items:[{commentId, productId, productName, windowId, windowName, authorName, authorAvatarUrl, score, content, images, tags, createdAt, discussionCount, discussions}], nextCursor, hasMore}`。匿名评价按公开脱敏口径返回；名称查询失败时 `productName` / `windowName` 为 null，前端回退显示编号；无可见档口时返回空页。

### 评价修改/删除权限与审计

- `PUT/DELETE /comments/{commentId}`：`CUSTOMER`（仅作者本人）、`RESTAURANT_MANAGER`（本餐厅范围）、`GENERAL_MANAGER`（全平台）；店主与系统管理员直接调用返回 403。
- `PUT/DELETE /comments/window-reviews/{reviewId}`：同上，窗口评价删除已把总经理加回角色表达式与范围判定。
- 审计动作：`COMMENT_UPDATE`、`COMMENT_DELETE`、`REVIEW_UPDATE`、`REVIEW_DELETE`；目标类型分别为 `COMMENT` / `REVIEW`，目标 ID 为公开评价标识，审计角色为 `RESTAURANT_MANAGER`、`GENERAL_MANAGER`。
- 删除为软删除：学生端评价列表、详情、评分汇总立即不可见，评分事件按既有 Outbox 链路更新商品投影；记录保留用于追责，当前无恢复入口。
- 店主保留讨论回复/隐藏：`GET/POST /comments/{commentId}/discussions`（菜品评价）、`GET/POST /comments/window-reviews/{reviewId}/discussions`（窗口评价）与 `POST /comments/discussions/{discussionId}/hide` 的角色口径不变。

### 商品服务内部名称接口（comment-service 调用，网关不路由）

- `GET /internal/products/names?productIds=1,2`：必须携带 `X-Internal-Token`；`productIds` 为 1–100 个正整数，返回 `{productId: productName}` 映射；不过滤上下架状态，缺失菜品不返回。
- `GET /internal/windows/names?windowIds=1,2`：用途与参数限制同上，返回档口编号到名称映射。

## 举报受理与违规处置（2026-12-30）

举报受理归属 user-service（队列、状态、角色与数据范围），评论正文与隐藏状态归属 comment-service。
两者通过 comment-service 的 `/internal/comments/**` 内部接口协作：提交举报时反查来源归属，受理时执行隐藏评论。

### 管理端接口（user-service，经 Gateway 前缀 `/api`）

| 方法与路径 | 权限及行为 |
|---|---|
| `GET /moderation/reports?status=&targetType=` | `SYSTEM_ADMIN` / `GENERAL_MANAGER` / `RESTAURANT_MANAGER`；按被举报次数倒序返回对象级聚合行，列表与摘要都按受理角色的类型与数据范围收敛 |
| `GET /moderation/reports/summary` | 同上；返回待受理、处理中、今日处置与累计举报条数，前三项按对象去重，末项是明细条数 |
| `PATCH /moderation/reports/status` | 同上；更新某对象的举报状态，可选携带处置动作；状态更新按对象整体生效，不逐条改明细 |

- `status` 可选，取值 `PENDING` / `PROCESSING` / `RESOLVED` / `REJECTED`，非法值返回 400；`targetType` 可选，取值 `COMMENT` / `AVATAR` / `NICKNAME`。
- 响应 `data`：`{targetType, targetTypeLabel, targetId, targetContent, targetUserUuid, targetUserName, reporterCount, reportTypes, reportCount, status, statusLabel, lastReportedAt}`。`reporterCount` 是参与举报的去重人数，`reportCount` 是累计条数；`targetUserUuid` 为空表示作者反查失败，未定位。
- 审计动作 `CONTENT_REPORT_RESOLVE`，目标类型与目标 ID 取请求体。

### 处置动作

请求体在 `targetType` / `targetId` / `status` 之外可选携带 `action`：

```json
{
  "targetType": "COMMENT",
  "targetId": "讨论公开标识",
  "status": "RESOLVED",
  "action": "HIDE_COMMENT"
}
```

| 动作 | 含义 | 允许的角色 | 允许的举报类型 |
|---|---|---|---|
| `HIDE_COMMENT` | 隐藏被举报的评论 | `SYSTEM_ADMIN`、`GENERAL_MANAGER`、`RESTAURANT_MANAGER` | 仅 `COMMENT` |
| `RESET_AVATAR` | 重置被举报账号头像 | 仅 `SYSTEM_ADMIN` | 仅 `AVATAR` |
| `RESET_NICKNAME` | 重置被举报账号昵称 | 仅 `SYSTEM_ADMIN` | 仅 `NICKNAME` |

- 不携带 `action` 时只更新状态，请求体形状与改造前一致；携带未知动作返回 400，不做静默忽略。
- 动作与举报类型不匹配返回 400（如对头像类举报执行 `HIDE_COMMENT`）；非系统管理员执行账号级动作返回 403。
- **动作先执行、成功后才改状态**：动作失败抛异常回滚，不会出现「显示已处置但内容仍可见」的半状态。
- 隐藏评论调用评论服务内部接口，来源标注 `REPORT:<reportId>`，评论服务据此写自己的审计；调用失败统一返回 `COMMON_503`「隐藏评论失败，请稍后重试」。
- 角色只决定「能做什么动作」，数据范围决定「能操作哪些对象」，两者必须同时成立。受理接口会按最新一条举报快照复核范围，绕过列表直接构造请求同样受限。

### 角色与数据范围矩阵

| 受理角色 | 可见举报类型 | 可见数据范围 | 可执行动作 |
|---|---|---|---|
| `SYSTEM_ADMIN` | 全部（`COMMENT` / `AVATAR` / `NICKNAME`） | 全部 | 隐藏评论、重置头像、重置昵称 |
| `GENERAL_MANAGER` | 仅 `COMMENT` | 平台范围：全平台评论类举报 | 隐藏评论 |
| `RESTAURANT_MANAGER` | 仅 `COMMENT` | 本餐厅来源（`source_restaurant_id`）或本档口来源（`source_window_id`） | 隐藏评论 |

- 持有全平台数据范围的经理可见全平台评论类举报；只持餐厅或档口范围的经理只能看到落在范围内的举报。
- 来源归属为空的历史记录（迁移前提交，或来源反查失败）不向食堂经理开放，只对系统管理员与全平台范围的总经理可见。
- 头像、昵称类举报与图片黑名单仍只由系统管理员处置，不向经理开放。

### 来源归属固化

学生提交评论类举报时，user-service 调用 comment-service 内部接口反查该讨论所属评价的档口与餐厅，
写入 `content_report.source_window_id` 与 `source_restaurant_id`，供食堂经理按数据范围筛选与处置：

- 反查失败或评论服务不可用时按来源留空保存，**不阻断举报受理**——队列里仍有内容快照与作者信息，只是该条记录不向食堂经理开放。
- 头像与昵称类举报不指向某个餐厅的档口，来源字段保持为空。
- 反查在举报事务内完成，只读一次内部调用；写入时固化来源，避免事后补查时评论已被撤回导致归属永久丢失。

### 评论服务内部接口（comment-service，网关不路由）

| 方法与路径 | 说明 |
|---|---|
| `GET /internal/comments/discussions/{discussionId}/source` | 仅服务间调用，必须携带 `X-Internal-Token`；返回 `{windowId, restaurantId}`；讨论不存在返回 404，档口缺失或商品服务调用失败返回 503 |
| `POST /internal/comments/discussions/{discussionId}/hide` | 仅服务间调用，必须携带 `X-Internal-Token`；请求体 `{source, operatorId}`，`source` 固定为 `REPORT:<reportId>`；已隐藏的讨论按幂等成功返回，作者已撤回的讨论返回冲突 |

## 支付管理端只读查询（2026-12-30）

按决策 D4，系统管理员与总经理可在管理端按订单查看全部支付单，用于退款核对与掉单排障。
本期**只读**：不提供关单、补偿重推、对账报表或人工改状态。

### 管理端接口（payment-service，经 Gateway 前缀 `/api`）

| 方法与路径 | 权限及行为 |
|---|---|
| `GET /payments/admin/orders/{orderId}` | `SYSTEM_ADMIN` / `GENERAL_MANAGER`；按订单返回全部支付单（按创建时间升序） |

- `orderId` 必须为正整数，否则返回 400「订单 ID 必须为正整数」。
- 响应 `data` 数组元素：`{paymentId, paymentNo, orderId, orderNo, channelCode, amount, paidAmount, status, channelTradeNo, successTime, createdAt, notifyCount, failReason}`。
  `status` 取值 `CREATED`（待支付）/ `SUCCESS`（支付成功）/ `FAILED`（支付失败）/ `CLOSED`（已关闭）；
  `channelCode` 取值 `MOCK`（模拟支付）/ `BALANCE`（余额支付）。
  视图**不含 `userId`**：付款人属于学生个人信息，管理端核对支付事实不需要。
- 订单存在但没有支付单时返回空数组；订单不存在或不在操作者范围内统一返回 404「订单不存在」。
- 只读接口不写管理操作审计：读操作不是处置动作。

### 可见性判定

- **角色门禁**在控制器层（`@PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")`）。
- **数据范围**在服务层：先向订单服务确认订单存在并取得所属档口，再按操作者的数据范围判定该订单是否可见。
  持有全平台范围的总经理可见全部订单；只持餐厅或档口范围的经理只能看到落在范围内的订单。
- **系统管理员按平台级只读**：与举报受理同一口径，系统管理员不受业务数据范围约束。
- 订单与支付单都是私有数据，**越权与不存在对外表现一致**（均为 404），避免用错误码差异探测订单是否存在。
- 范围事实不可确认（范围服务不可用、订单缺少档口归属）时一律失败，不会把「查不到」当成「没有支付单」。

### 管理端页面入口

- 订单工作台（`OrdersView`）的行内「支付单」按钮，打开只读支付单对话框。
- 退款审批（`RefundQueueView`）的审批弹窗内展示该订单的支付单，便于退款前核对收款事实。
- 两处入口均只对系统管理员与总经理渲染；前端隐藏入口不是安全边界，后端仍按角色与数据范围复核。

两个接口都不在网关 `/api/**` 路由内，外部不可达。角色与数据范围由用户服务受理侧校验，评论服务只负责凭据校验、参数校验与归属查询。

## AI 长期记忆「对话确认」链路（2026-12-30）

助手对话在回答结束后会判断用户本轮是否明确表达了一个值得长期记住、且尚未记录过的偏好。
判断结果以「待确认提议」随响应下发，**不会自动写入记忆**；用户点「记住」后才会调用确认接口落库。

### 对话响应新增字段（ai-service，经 Gateway 前缀 `/api`）

| 方法与路径 | 权限及行为 |
|---|---|
| `POST /ai/chat` | `CUSTOMER`；响应 `data` 新增可选字段 `memoryProposal` |
| `POST /ai/chat/stream` | `CUSTOMER`；`done` 事件的数据即 `AiChatResponse`，同样携带 `memoryProposal` |

- `memoryProposal` 为 `null`（无提议）或 `{ "content": "一句话偏好" }`，例如 `{ "content": "不吃辣" }`。
- 字段缺失或结构不合法时按无提议处理：旧客户端忽略未知字段即可，不影响原有解析分支。
- 提议只表示「建议记住」，不代表已生效的记忆；真正写入仍走下面的确认接口。
- 提议不会在每轮回答都出现：只有用户消息命中偏好表达词且模型判定存在可记偏好时才下发；
  同一会话最多一条，同一用户相同内容不重复提议（与已有记忆归一化比对）。
- 判定失败（Redis 不可用、模型不可用、输出不可解析、复核不通过）一律按无提议处理，不影响本轮回答返回。
- 金额、库存、订单状态、账号与身份信息不进入提议；服务端在写入前再过一次长度与敏感校验，前端不参与判定。

### 学生端确认写入接口（ai-service，经 Gateway 前缀 `/api`）

| 方法与路径 | 权限及行为 |
|---|---|
| `POST /ai/memory/confirm` | `CUSTOMER`；写入一条长期偏好，来源固定记为 `BUSINESS_CONFIRMED` |

- 请求体 `{ "content": "一句话偏好" }`，长度与内容校验与 `POST /ai/memory` 完全一致。
- 内容含手机号、证件号、地址、订单号或金额时返回 `AI_400_05`；超出长度上限返回 `AI_400_02`。
- 功能未开启或当前账号不在灰度白名单内时返回 `AI_503_11`，此时页面保留提议条并展示服务端原文，允许重试。
- 同一用户相同内容按内容哈希幂等返回已有条目，不会产生重复记忆。
- 该接口标注 `@AuditCoverageExempt`：写入事实由 `ai_user_memory` 台账的来源与时间承载，不进管理操作审计。

### 相关接口

| 方法与路径 | 权限及行为 |
|---|---|
| `GET /ai/memory` | `CUSTOMER`；读取本人已保存的长期偏好列表 |

相关设计口径见 [AI_MEMORY_PLAN.md](../../plans/ai/AI_MEMORY_PLAN.md) §17。

## 管理端知识库详情与检索测试（2026-12-30）

管理端知识库页新增只读详情抽屉与检索测试入口，用于核对单篇台账状态与验证检索效果；两者都只读，不写台账或向量，不影响学生端帮助中心检索。

### 接口（ai-service，经 Gateway 前缀 `/api`）

| 方法与路径 | 权限及行为 |
|---|---|
| `GET /ai/admin/knowledge/documents/{id}` | `SYSTEM_ADMIN` / `GENERAL_MANAGER`；返回单篇文档台账详情 `AiKnowledgeDocumentVO`；文档不存在或已删除返回 404（`AI_404_03`）；只读豁免审计 |
| `POST /ai/knowledge/search` | 任意已认证用户；请求体 `{query, topK?, minSimilarity?, category?}`，`query` 必填且最长 500，`topK` 1~100，`minSimilarity` 0~1，`category` 可选最长 64；返回 `{query, hits}`，`hits` 按相似度降序；向量库未启用或检索失败返回 503（`AI_503_05`）；只读豁免审计 |

- 详情抽屉展示标题、原件来源、分类、格式与版本标签、启用状态、切块数、向量索引状态、最近索引时间、向量模型与索引结构，并提供原件下载入口（凭 `fileKey` 走文件服务）。
- 文档索引状态不是 `READY` 时，抽屉提示「向量索引未就绪」，不作为错误处理；索引失败时额外展示服务端 `lastError` 摘要。
- 检索测试只提交查询词与可选分类，`topK` 与相似度阈值取服务端默认值；命中片段展示标题、分类、章节/块序号、片段正文、相似度与向量写入时间。
- 是否无结果以服务端返回 `hits` 是否为空为准，前端不按分数二次过滤；空结果展示「没有命中片段」。
- 详情与检索测试入口仅对 `SYSTEM_ADMIN`、`GENERAL_MANAGER` 渲染（与 `AI_KNOWLEDGE_ALLOWED_ROLES` 一致）；其他角色调用管理详情接口由后端拒绝（403）。检索接口本身按任意已认证用户开放，供对话工具与帮助中心复用。

## 工单向量索引回填管理入口（G8，2026-12-30）

管理端工单页（`TicketsView.vue`）工具区新增「补齐向量索引」按钮，仅对 `SYSTEM_ADMIN`、`GENERAL_MANAGER` 渲染（常量 `TICKET_INDEX_BACKFILL_ALLOWED_ROLES`）；餐厅经理与店主不渲染按钮，直接调用接口也由后端拒绝（403）。单次点击只执行一批，页面不轮询、不自动续跑。

| 方法与路径 | 权限及行为 |
|---|---|
| `POST /support/management/tickets/ai-index/backfill` | `SYSTEM_ADMIN` / `GENERAL_MANAGER`；参数经 **Query 查询参数**传递（`@RequestParam`，非请求体）：`beforeId`（可选 Long，扫描内部主键 `id < beforeId` 的工单，按 `id DESC` 排序；为空从最新工单开始）、`limit`（可选，默认取 `support.ai.index-sync-batch-size` 即 50，服务端夹取到 1~100）；审计 `TICKET_AI_INDEX_BACKFILL`（`targetType=TICKET`、`targetId=backfill`） |

- 响应 `data`：`{scanned, changed, unchanged, failed, nextBeforeId, hasMore}`。`scanned` 为本批扫描工单数，`changed` 为实际重算向量并写入的条数，`unchanged` 为内容哈希未变化跳过的条数，`failed` 为单条索引异常计数（单条失败不中断整批）；`hasMore=true` 时 `nextBeforeId` 为本批最后一条工单内部主键，否则为 `null`。
- 游标语义：游标是内部主键而非公开工单 UUID；重复以同一 `beforeId` 执行时内容未变的工单按 `unchanged` 跳过，不会重复写入向量，满足幂等要求。`nextBeforeId` 取本批截取后最后一条**已处理**工单的内部主键，下一批查询条件为 `id < nextBeforeId`（多取 1 条仅用于判断 `hasMore`，不参与处理），因此既不重复处理该条，也不会漏掉排在它后面的下一条；`hasMore=false` 时 `nextBeforeId` 为 `null`。
- 失败与开关：`support.ai.enabled=false` 时返回 503 业务异常「工单 AI 功能未开启」；非授权角色返回 403。管理端失败时在确认弹窗内展示服务端原文，并保留原游标供原游标重试；成功后关闭弹窗，在工具栏下方展示「本次处理 N 条（更新 X、跳过 Y、失败 Z），下一批游标 W」。

## 遗留 / 兼容接口收口（G10，2026-12-30）

按 G10 的清理判据「只有无任何调用方、且无对外文档承诺的接口才删除」执行收口。删除前已全仓检索（后端各服务 `src/`、管理端 `src/`、学生端 `api/` 与 `pages/`、`docs/`、脚本与工具），确认无调用方后删除；涉及旧客户端兼容的保留不改行为，仅在此标注。

### 已下线（无调用方）

| 方法与路径 | 原属服务 | 下线依据 |
|---|---|---|
| `GET /products/{productId}/rating` | product-service | 与 comment-service 的 `GET /comments/products/{productId}/rating` 功能重复，全仓无调用方；评分权威口径统一走评论服务 |
| `GET /payments/{paymentId}` | payment-service | 按内部支付单 ID 查询，学生端统一走 `/payments/order/{orderId}`，管理端只读核对走 `GET /payments/admin/orders/{orderId}`，全仓无其他调用方 |
| `GET /search/products/semantic` | search-service | 语义能力已并入 `GET /search/products` 混合检索（`naturalQuery`），独立入口无前端或其他服务调用；`search.hybrid.enabled=false` 时该接口仍回落纯关键词检索，故整体下线不影响降级路径 |

评分事件与 `product_rating_stats` 投影链路（comment-service 发布 `product-rating-changed-v1`、product-service 消费）不受影响，仅移除对外 HTTP 查询入口。

### 保留（兼容接口，本期只做文档标注，不改行为）

| 方法与路径 | 现状 | 保留原因与废弃计划 |
|---|---|---|
| `GET /orders/rankings/sales` | order-service 旧入口，`CUSTOMER` 可见，转发到 statistics-service 的 `/statistics/rankings/sales` 并透传原始 JWT | 兼容尚未切换的旧客户端；订单服务不重复查订单库、不缓存、不自算排名。废弃计划：待确认无旧客户端调用后下线，统一由统计服务直达；下线前保持行为不变 |
| `POST /auth/account-activation/verify` | 历史验证码邮件兼容，匿名（网关与认证服务白名单） | 见上文「邀请开通账号与激活（2026-12-04）」章节——新开通与重发都不再生成验证码，仅兼容存量验证码邮件，不清理 |

`.local/audit/endpoints.txt` 中的相关行是本地一次性审计产物，不属于对外契约，随下次重新导出覆盖，不单独维护。
