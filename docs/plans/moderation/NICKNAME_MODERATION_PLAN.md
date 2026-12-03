# 违规昵称处置方案：原名挂长标记 + 昵称黑名单 + 处罚升级

> 状态：**已实现（v3，2026-12-03）**。三个库的迁移已在开发库执行并核验（列宽 128、中文注释 HEX 正常、
> `nickname_blacklist` 表存在）；后端处置与词库接口、管理端「重置昵称」与「昵称黑名单」页、用户端输入清洗与长名省略均已落地。
> 运行期验收（真实处置后旧端 401、原名无法改回、再犯自动封禁 7 天）尚未执行，性质同台账 A 组闸门。
> 前置：违规头像处置已落地，见 `VIOLATION_MODERATION_PLAN.md`（封禁截止时间 + 处罚升级制）；
> 账号处置入口为 `UserModerationAdministrationController`。
> 定位：本文件只解决"违规昵称"一类处置。举报入口（台账 B6）不在范围内，但接口按可复用设计。

**相对前两版的关键变更**：

| 项 | v1 | v2 | v3（本文） |
|---|---|---|---|
| 处置后的昵称 | `用户`+`user_no`，违规文本被抹掉 | 原名截断到 57 + `#` + **6 位** hash | **完整原名 + `#` + 16 位 hash**，原名一个字都不截 |
| 列宽 | 不动 | 不动（靠截断硬塞进 64） | **`users.username` 64 → 128，并把三张昵称快照表一起扩到 128** |
| 黑名单 | 不做 | 规范化 + 包含匹配 | 同 v2 |
| 历史快照回溯 | 必做 | 本期不做 | 本期不做（§3.7） |

v2 的理解偏差已修正：把原名截到 57 再拼短后缀，本质仍是"改写昵称"；v3 是"原名原样保留 + 挂一串标记"。

---

## 一、结论摘要

四句话：

1. **处置形态是"挂标记"，不是"改写"**。新昵称 = 原昵称（完整保留）+ `#` + 16 位随机 hex，例「代刷课加V#a3f9c2e17b4d8065」。原名后面长了一串，但一个字都没动，管理员和举报人一眼能对上号。
2. **必须扩列宽，且不止一列**。`users.username` 只有 `VARCHAR(64)`，放不下 81 字的处置名；更关键的是评论服务把昵称写死截断到 64（三处硬编码），只改用户表会导致发评论时 hash 被静默切掉。要改 5 列 + 3 个常量。
3. **改名必须配一次令牌作废**。昵称随 JWT 的 `username` 声明下发，评论/评价发布时从令牌取值落快照；不作废旧令牌，最长 1800 秒内用户仍能以旧昵称发言。
4. **黑名单用"规范化 + 包含匹配"**。去空白只解决"加空格"这一种变体；精确匹配挡不住 `原名#hash`（本方案自己的产物）、`原名！`、全角混写。

---

## 二、为什么不能照搬头像方案

| 维度 | 违规头像 | 违规昵称 |
|---|---|---|
| 处置对象 | 一个文件（`avatar_file_key` 指向的对象） | 一个字段（`users.username`） |
| 能否"封内容" | 能：按 SHA-256 派生 `object_key` 落 `file_blacklist`，换键重传也挡住 | 只能靠词库拦字符串，且必须用包含匹配 |
| 历史展示 | 评论/评价读**实时**头像，列清空即全端回落默认头像 | 读 `author_name` **快照**，改账号不影响历史 |
| 长度约束 | 无（文件键定长） | 有：`VARCHAR(64)` + 唯一索引，81 字处置名放不下，必须扩列 |
| 生效是否即时 | 即时 | 不即时：旧访问令牌里还是旧昵称，最长 1800 秒 |
| 是否影响登录 | 否 | 否（登录按 `user_no` 或邮箱，昵称只是展示名） |
| 重复违规怎么拦 | 同一张图重传被 403 | 词库拦"同一段文字"，改标点但仍命中词条时也拦得住 |

---

## 三、六个设计决定

### 3.1 D1：处置名 = 完整原名 + `#` + 16 位随机 hash

```
{原名，完整保留}{'#'}{16 位小写十六进制}
例：代刷课加V        →  代刷课加V#a3f9c2e17b4d8065
    考试包过兼职日结  →  考试包过兼职日结#7c1d90b6e4a2f358
```

| 项 | 规则 |
|---|---|
| hash 来源 | `SecureRandom.nextBytes(8)` 转 16 位小写 hex（64 bit 随机空间），不用 `Math.random` |
| hash 长度 | 16 位，常量 `NICKNAME_TAG_HASH_LENGTH`。要更长只改常量 + 列宽，不改逻辑 |
| 分隔符 | `#`，常量 `NICKNAME_TAG_SEPARATOR` |
| 原名处理 | **原样保留，不截断、不打码、不转义** |
| 总长 | 最长 64 + 1 + 16 = 81 字符（`users.username` 扩到 `VARCHAR(128)`，余量 47 字） |
| 重复处置 | 若原名已以 `#[0-9a-f]{16}` 结尾，先剥掉旧后缀再拼新后缀，避免 `代刷课#a3f9…b8065#7c1d…f358` 越滚越长 |
| 冲突 | `uk_users_username` 冲突时重新生成 hash，最多 5 次；仍冲突 409「昵称生成冲突，请指定新昵称」 |
| 自定义 | 保留 `replacement` 参数，管理员可直接指定新昵称（走"管理员豁免"，不过黑名单，日志留 warning） |

**为什么不用 6 位**：6 位 hex 只有 1677 万空间，同校用户量 + 反复处置后碰撞概率不可忽略，而碰撞的表现是"两个不同的人挂着同一个标记"，排查成本远高于多几个字符。16 位（64 bit）在实际量级下可视为不碰撞。

### 3.2 D1 续：为什么用户自助改昵称仍限 64 字

处置名可以是 81 字，但用户自己改昵称（`PUT /users/me/profile`）和注册仍然只允许 2–64 字。这个**不对称是刻意的**：

1. **防伪装**。若允许用户写 81 字，他就能把昵称设成「某某同学#a3f9c2e17b4d8065」，冒充已被处置的账号或伪造"官方标记"。长度上限让系统标记与用户输入天然分层。
2. **防撑破布局**。评价区、讨论楼、账号列表都是按 64 字设计的行高与省略策略，81 字只在处置场景出现，前端单独处理即可。

配套一条校验：用户侧昵称若匹配 `#[0-9a-f]{16}$`，直接拒绝（409「该昵称格式不可用」）。64 字以内也能伪造 `某某#a3f9c2e17b4d806`，这条把它堵住。误伤概率极低——正常昵称不会以 16 位 hex 结尾。

**必须先说清的副作用**：这是"标记式"处置，不是"清除式"。改名后公开页面上显示的仍是「代刷课加V#a3f9c2e17b4d8065」，违规文本还在，直到用户自己改成合规昵称。

补偿手段两条：

1. 改名同时把原昵称收进黑名单（§3.3），用户**改不回原名，也改不成任何包含原名的字符串**，包括系统刚给他的那个处置名——这会逼他必须换个干净的名字。
2. 站内信要求"24 小时内设置合规昵称"，超时由管理员再点一次（第二次触发即自动封 7 天，§6）。

若评审认为"违规文本一秒都不能留"，唯一正确的做法是回退到 v1 的 `用户+userNo`——**不是打码**。打码会让处置名与举报截图、历史快照对不上，排查成本高于收益。

### 3.3 D2：昵称黑名单用"规范化 + 包含匹配"

**为什么不能精确匹配**：去空白只解决"加空格绕过"。精确匹配挡不住以下变体，而第一种正是本方案自己的产物：

| 变体 | 精确匹配 | 包含匹配 |
|---|---|---|
| `代刷课加V`（原名） | 拦住 | 拦住 |
| `代刷课加V#a3f9c2e17b4d8065`（系统生成的处置名） | **放过** | 拦住 |
| `代刷课加V！` | **放过** | 拦住 |
| `代 刷 课 加 V`（全角空格） | **放过** | 拦住（规范化后命中） |

**规范化函数**（存词条与校验输入共用同一份）：

```
raw
 → Normalizer.normalize(raw, Form.NFKC)   // 全角转半角、兼容字符归一，U+3000 也变 U+0020
 → 删除全部空白与不可见字符（字符集见 3.4）
 → toLowerCase(Locale.ROOT)
```

顺序不能颠倒：先 NFKC 再删空白，否则全角空格要单独再处理一遍。

**匹配**：

```
blocked = 词库中任一 enabled 词条 t，使 normalizedInput.contains(t)
```

- 词条量级预计几十到几百条，每次改昵称全表读 `enabled=1` 后暴力 `contains`，`O(词条数 × 81)`，微秒级。**不做缓存、不做 Aho-Corasick**。
- 自动收录要求规范化后 ≥2 字（1 字词条如「傻」会命中「傻瓜相机」）；1 字词条只允许人工录入并在列表标黄。
- 命中统一返回 409「昵称包含不允许使用的词语，请修改」，**不回显命中哪个词**，避免被当词库探测器刷。

**词条来源**：

| 来源 | `source` | 说明 |
|---|---|---|
| 处置自动收录 | `RESET` | 点「重置昵称」时把**原昵称**（规范化后 ≥2 字）写入词库，同事务。这是让黑名单真正生效的关键一步 |
| 人工录入 | `MANUAL` | 黑名单页补充尚未处置但已知的违规词 |
| 初始词库 | — | **不预置**。词表强依赖本校场景，凭空塞一批只制造误伤 |

词条列宽 `VARCHAR(64)`，只收原昵称（≤64），不收 81 字的处置名。

### 3.4 D3：昵称不允许带空白，输入侧统一清洗

"输入时去掉"比"校验时拒绝"体验好，也让黑名单少掉一整类变体。清洗规则：

```
删除：半角空白 U+0020、制表 U+0009、换行 U+000A/U+000D、换页 U+000C
      全角空格 U+3000、不换行空格 U+00A0
      零宽字符 U+200B / U+200C / U+200D、字节序标记 U+FEFF
```

三个实现要点：

1. **不能用 `replaceAll("\\s+", "")`**。Java 的 `\s` 默认只含 `[ \t\n\x0B\f\r]`，**不含全角空格 U+3000 和 U+00A0**——用户敲一个全角空格就绕过了。要按 `Character.isWhitespace(cp) || Character.isSpaceChar(cp)` 加显式零宽字符集合逐码点过滤。
2. **清洗在长度校验之前**：纯空格输入清洗后为空 → 400「昵称格式不正确」。
3. **顺手修掉一个既存 bug**：现有 `updateOwnProfile` 与 `register` 用 `name.length() < 2 || > 64` 校验，`String.length()` 数 UTF-16 单元（一个 emoji 算 2），而 MySQL `VARCHAR` 数码点。结果是 32 个 emoji 会被误拒、库里其实放得下 64 个。改 `codePointCount(0, name.length())` 后两侧口径一致。

清洗后统一走 `NicknameRules.clean(raw)`，这是唯一入口：

| 入口 | 现状 | 改动 |
|---|---|---|
| `POST /users`（注册） | `UserServiceImpl#register` 里 `.trim()` | 改调 `clean`，再查重 |
| `PUT /users/me/profile`（改昵称） | `UserServiceImpl#updateOwnProfile` 里 `.trim()` | 同上，并加黑名单与"疑似处置标记"校验 |
| 引导账号（`UserBootstrapRunner`） | 固定配置名 | 不动，配置值不经用户输入 |

清洗后的值才是查重与落库的值，因此「小 明」和「小明」会被判为同一昵称——这是正确行为。

### 3.5 D4：改名同时作废旧令牌（递增 `credential_version`）

事实链：

1. `JwtTokenService#createAccessToken` 把 `username` 写进 JWT 声明，`ACCESS_TOKEN_TTL_SECONDS = 1800`。
2. 评论、评价、讨论发布时取 `jwt.getClaimAsString("username")` 落 `author_name`。
3. 刷新令牌时会重新读身份，新令牌带新昵称——但**手上的旧访问令牌仍有效到过期**。

不作废旧令牌，处置后最长 30 分钟内该用户仍能以旧昵称发言，公开页面上继续出现违规名。

```
UPDATE users
SET credential_version = credential_version + 1,
    sessions_revoked_at = NOW(),
    updated_at = NOW()
WHERE user_id = ?
```

`sessions_revoked_at` 必须一起写：认证服务靠"版本不一致 + 该标记存在"才返回"您的账号已被管理员强制下线，请重新登录"，否则误报"登录密码已重置"。注意改角色路径会清空该标记，不要复用那条 SQL。

代价写进确认框：目标账号所有端立即 401，需要重新登录一次。

### 3.6 D5：处置走内部写路径，不过用户侧校验

处置不能复用 `updateOwnProfile`：那里会走黑名单与长度校验，而处置名恰好包含被拉黑的词条、且长度 81 超过 64，必然自相矛盾。

```
UPDATE users SET username = :new, updated_at = NOW()
WHERE user_id = :id AND username = :old
```

带 `username = :old` 的乐观条件，并发第二次点击影响 0 行 → 409「昵称已被并发处置，请刷新后确认」。

### 3.7 D6：历史快照本期不回溯（建议，待确认）

v1 把历史同步列为必做，理由是"违规昵称继续挂在公开页面等于没处置"。改成"原名 + 长标记"后这个理由不成立：

- 回溯后历史显示「代刷课加V#a3f9c2e17b4d8065」，不回溯显示「代刷课加V」——**两版都含违规文本**，回溯只是多了个后缀。
- 成本是 comment-service 新增内部接口 + 跨服务一致性处理（约 0.5 人日）。

本期不做。注意这与 §4 的**列宽扩容是两件事**：列宽必须改（否则新评论写不进去），历史行不用改（旧值本来就是短昵称，落在 128 列里完全合法）。

用户自行改昵称同样不回溯，与当前产品行为一致——`author_name` 是发布时的快照，不是当前值的投影。

---

## 四、数据模型：三个库、五列、三个常量

### 4.1 列宽扩容（必须，同一批次上线）

| 库 | 表.列 | 现状 | 目标 | 为什么必须 |
|---|---|---|---|---|
| `user_db` | `users.username` | `VARCHAR(64)` | `VARCHAR(128)` | 81 字处置名放不下 |
| `comment_db` | `comments.author_name` | `VARCHAR(64)` | `VARCHAR(128)` | 新评论落快照，64 会截断 |
| `comment_db` | `window_reviews.author_name` | `VARCHAR(64)` | `VARCHAR(128)` | 同上 |
| `comment_db` | `review_discussion.author_name` | `VARCHAR(64)` | `VARCHAR(128)` | 同上 |
| `notification_db` | `order_chat_message.sender_name` | `VARCHAR(100)` | `VARCHAR(128)` | 聊天若在用，同理会截断 |

索引安全性已核：`uk_users_username` 是**整列索引、无前缀长度**（`V1` 第 44–47 行），`VARCHAR(128)` 在 utf8mb4 下最长 512 字节，低于 InnoDB 旧行格式 767 字节上限，不需改索引定义。

历史数据不受影响：扩宽不是截断，旧值原样保留。

### 4.2 代码常量（不改就是静默截断）

| 位置 | 现状 | 改动 |
|---|---|---|
| `CommentServiceImpl` 第 155 行 | `authorName.substring(0, Math.min(64, ...))` | 改调 `NicknameRules.snapshot(authorName)`，按 128 码点截断 |
| `WindowReviewServiceImpl` 第 150 行 | `author.substring(0, Math.min(64, ...))` | 同上 |
| `ReviewDiscussionServiceImpl` 第 78/796 行 | `MAX_NAME_LENGTH = 64` | 改 128，并按码点截断 |

这三处是本次改动**最容易漏、后果最隐蔽**的地方：只改表不改代码，用户发评论时昵称仍被切到 64 字，16 位 hash 只剩前 7 位，看起来像另一个标记；若昵称含 emoji，`substring` 还可能劈开代理对，落库变乱码。

统一抽成 `NicknameRules.snapshot(String)`，三处共用，避免下次再各写一遍 64。

### 4.3 新增表：昵称黑名单

`user_db V18` 中建表：

```sql
CREATE TABLE nickname_blacklist (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    term        VARCHAR(64)  NOT NULL COMMENT '词条原文，按录入时的写法保存',
    normalized  VARCHAR(64)  NOT NULL COMMENT '匹配用：NFKC + 去全部空白/零宽 + 小写',
    source      VARCHAR(16)  NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL 人工录入 / RESET 处置自动收录',
    enabled     TINYINT      NOT NULL DEFAULT 1 COMMENT '1 生效 / 0 停用（误收录时用）',
    note        VARCHAR(255) NOT NULL DEFAULT '' COMMENT '备注，如"误判，2026-12-05 停用"',
    operator_id BIGINT       NOT NULL DEFAULT 0 COMMENT '录入人；自动收录时为执行处置的管理员',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_nickname_blacklist_normalized (normalized),
    KEY idx_nickname_blacklist_enabled (enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '昵称黑名单词条：处置自动收录 + 人工补录';
```

- `normalized` 唯一键保证「代刷」与「代 刷」不会录成两条；由应用层生成，**不用 MySQL 生成列**（MySQL 没有 NFKC 函数，口径会不一致）。
- `utf8mb4_unicode_ci` 本身大小写不敏感，应用层 `toLowerCase` 是冗余但无害的，它保证 Java 匹配与 MySQL 唯一键同一口径。
- 同迁移把 `user_violation.type` 注释从"当前仅 AVATAR"改成"AVATAR / NICKNAME"，`detail` 注释改成"处置摘要：`旧值=>新值`"。

### 4.4 复用 `user_violation`

| 列 | 昵称处置时的值 |
|---|---|
| `type` | `NICKNAME`，与 `AVATAR` 分开计数。混在一个账本会导出"因头像违规被封的人改个昵称直接升格封 7 天" |
| `detail` | `原名=>新名`（如 `代刷课加V=>代刷课加V#a3f9c2e17b4d8065`）。64+2+81=147 字符，`VARCHAR(255)` 放得下 |
| `action` | `WARN` / `AUTO_BAN_7D` |
| `operator_id` | 执行处置的管理员 |

存"旧=>新"而不是只存旧值，是为了让重复提交判定有据可依（§5.2 第 3.a 步），不必解析审计日志。

### 4.5 迁移编号与上线顺序

| 脚本 | 内容 |
|---|---|
| `user_db/V18__widen_username_and_create_nickname_blacklist.sql` | `ALTER TABLE users MODIFY username VARCHAR(128) NOT NULL;` + 建黑名单表 + 修正 `user_violation` 注释 |
| `comment_db/V8__widen_author_name.sql` | 三张表 `MODIFY author_name VARCHAR(128) NOT NULL` |
| `notification_db/V10__widen_sender_name.sql` | `MODIFY sender_name VARCHAR(128) NOT NULL` |

**顺序不能反**：先执行三个库的迁移，再发布包含新代码的版本，最后才在管理端开放「重置昵称」入口。反过来的后果是：处置生成 81 字昵称 → 用户发评论 → 旧列宽报 `Data too long`（严格模式）或被静默截断（非严格模式）。

执行注意（按项目迁移约定）：脚本首行必须是 `SET NAMES utf8mb4;`；`MODIFY` 要给完整列定义（`username` 原为 `NOT NULL` 无默认值，必须照写，漏写会丢约束）；`users` 表扩列可能触发重建表，按当前数据量可接受，执行前照例备份。

---

## 五、接口设计

### 5.1 处置接口

```
POST /users/{userUuid}/nickname/reset
Content-Type: application/json

{ "replacement": "可选，2-64 字；缺省则用 原名#16位标记" }
```

归入 `UserModerationAdministrationController`（类级 `hasRole('SYSTEM_ADMIN')`），与 `avatar/reset` 并列。

响应：

```json
{ "nickname": "代刷课加V#a3f9c2e17b4d8065", "blacklisted": true, "violation": "WARN" }
```

### 5.2 服务端处理顺序

```
1. 参数与身份校验
   - 操作者不能是目标本人 → 403（与头像、强制下线同一条硬约束）
   - 目标不存在 → 404
2. 行锁读取目标账号（不筛 status：已封禁账号的昵称同样挂在线上）
3. 计算目标昵称
   - replacement 非空：clean 后校验 2-64 码点；与当前相同 → 409「昵称未发生变化」
   - replacement 为空：
     a. 若最近一条 NICKNAME 前科的 detail 以 "=>" + 当前昵称 结尾
        → 视为重复提交，直接返回上次结果（不重复记账、不重复计罚、不重复踢人）
     b. 否则 原名（剥旧 #16位 后缀）→ 原样保留 → 拼 #新16位
4. 唯一性检查：selectByUsername(target) 命中其他账号 → 重新生成 hash（≤5 次）后仍冲突 → 409
5. 条件更新（防并发）
   UPDATE users SET username = :new
   WHERE user_id = :id AND username = :old
   影响行数 != 1 → 409「昵称已被并发处置，请刷新后确认」
6. 作废旧令牌：递增 credential_version + 写 sessions_revoked_at
7. 收录黑名单（同事务）
   normalize(旧昵称) 长度 ≥ 2 且未存在 → INSERT（source=RESET，enabled=1）
8. 审计 USER_NICKNAME_RESET：before = 旧昵称，after = 新昵称
9. 升级制计数与量刑（同事务）
   n = 该用户 NICKNAME 类型、最近 30 天前科数（不含本次）
   n == 0 → WARN；n >= 1 → AUTO_BAN_7D（目标已封禁或为最后一个启用的系统管理员时降级为 WARN）
   插入 user_violation（detail = "旧=>新"）
10. 事务提交后：发警告站内信（复用 ViolationWarningClient，文案按类型分支）
```

第 3.a 步解决"改名成功但通知失败、管理员再点一次"的场景：靠 `detail` 里的新值识别重复提交，避免第二次点击把 hash 又换一遍、前科多记一条。

### 5.3 黑名单管理接口

```
GET    /moderation/nickname-blacklist?keyword=&enabled=   → { items: [{id, term, source, enabled, note, createdAt}] }
POST   /moderation/nickname-blacklist                     { term, note }
PATCH  /moderation/nickname-blacklist/{id}                { enabled }
DELETE /moderation/nickname-blacklist/{id}
```

- 用独立前缀 `/moderation/`，避开 `UserController` 上可能存在的 `/users/{id}` 路径参数映射。
- 同样 `hasRole('SYSTEM_ADMIN')`。
- `POST` 由服务端算 `normalized`，重复则 409「词条已存在（含空格或全角变体）」，`term` 超 64 字直接 400。
- 本接口非必需：核心场景（改不回原名）靠自动收录即可运转，页面只用于补录与纠正误收录。

---

## 六、处罚升级制

| 前科数（30 天内，`NICKNAME`） | 处罚 | 效果 |
|---|---|---|
| 0 | `WARN` | 发站内信警告，不改账号状态（本次已改名 + 已踢下线） |
| ≥ 1 | `AUTO_BAN_7D` | `status=0`、`banned_until = now + 7 天`，并写 `USER_STATUS_UPDATE` 审计，前后值注明自动升级 |

两条降级规则沿用头像实现：

- 目标已处于封禁状态 → 降级 `WARN`，不覆盖更重的既有量刑（例如永久封禁）。
- 目标是最后一个启用的系统管理员 → 降级 `WARN`，避免"无人可管理"。

通知复用 `/internal/notifications/violation-warning`，**notification-service 不改代码**：

```
WARN：标题「昵称违规警告」
      正文「您的昵称违反社区规范，已被重置为「{新昵称}」。这是首次违规，仅作警告；
            请在 24 小时内设置合规昵称，30 天内再次违规将被自动封禁 7 天。」
AUTO_BAN_7D：标题「账号已被封禁」
      正文「您的昵称再次违规，已被重置为「{新昵称}」，账号已被自动封禁 7 天。
            解封后请设置合规昵称。」
```

改动点是 `sendViolationWarningQuietly` 的文案按 `type` 分支（当前硬编码头像口径）。注意 81 字昵称塞进正文，站内信列表要能换行，不能溢出。

---

## 七、管理端改造

| 位置 | 改动 |
|---|---|
| `src/api/accounts.ts` | 新增 `resetNickname(userUuid, replacement?)`，返回 `{ nickname, blacklisted, violation }` |
| 账号页行内操作 | 「重置头像」旁增加「重置昵称」；对当前登录账号置灰并标注「本人」 |
| 确认框 | 三项说明：昵称将改为 `原名#16位`、原名会加入黑名单、目标账号所有端需重新登录。**必须写明"原昵称文本会一直显示到用户自行修改"** |
| 可选输入 | 对话框内提供"新昵称（留空则使用 原名#标记）"，带 2–64 字校验 |
| 结果反馈 | 成功提示带新昵称；`violation=AUTO_BAN_7D` 时追加"已自动封禁 7 天" |
| 昵称列展示 | 81 字会撑破表格：单行 `text-overflow: ellipsis` + `title` 全名，另配复制按钮复制全名 |
| 黑名单页 | 新增「昵称黑名单」页（仅系统管理员）：列表带来源标签、启停开关、新增/删除、关键词搜索，放在「账号与权限」分组 |
| 昵称输入框 | 个人资料与注册页提示"昵称不能包含空格"，前端先行过滤，服务端仍兜底清洗；`maxlength=64` 保持不变 |

用户端评价区、讨论楼同样要对长昵称做省略。页面文案按约定只讲"发生什么、需要做什么"，不解释为什么这样设计。

---

## 八、失败语义

| 场景 | HTTP | 提示 | 说明 |
|---|---|---|---|
| 对本人执行 | 403 | 不能对本人执行昵称处置，请走个人资料自助修改 | 与头像同一条硬约束 |
| 目标不存在 | 404 | 用户不存在 | 目标校验 |
| `replacement` 长度非法 | 400 | 昵称长度为 2 至 64 个字符 | 与本人改昵称同一规则 |
| `replacement` 与当前相同 | 409 | 昵称未发生变化 | 显式失败，避免空操作被当成成功 |
| 新昵称被占用 | 409 | 昵称已被使用 | 沿用现有文案，`utf8mb4_unicode_ci` 下大小写视为相同 |
| 并发处置 | 409 | 昵称已被并发处置，请刷新后确认 | 条件更新带旧值，只有一方生效 |
| 连续 5 次 hash 冲突 | 409 | 昵称生成冲突，请指定新昵称 | 概率可忽略，交人工 |
| 本人改昵称命中黑名单 | 409 | 昵称包含不允许使用的词语，请修改 | **不回显命中词**，防探测 |
| 本人昵称形如 `xxx#16位hex` | 409 | 该昵称格式不可用 | 防伪造处置标记 |
| 本人昵称为纯空白 | 400 | 昵称格式不正确 | 清洗后长度 0 |
| 通知服务不可用 | 200 | 无感 | 处置已生效，通知失败只记日志 |
| 自动封禁降级 | 200 | 提示"已重置，未加罚" | 目标已封禁或为最后一个管理员 |
| 身份服务不可用 | 503 | 身份服务暂不可用 | 失败不降级放行 |

---

## 九、实施步骤与工作量

| 步骤 | 模块 | 内容 | 预估 |
|---|---|---|---|
| 1 | 三库迁移 | `V18` 扩 `users.username` + 建黑名单表；`comment_db V8` 扩三列；`notification_db V10` 扩 `sender_name` | 0.3 天 |
| 2 | user-service | `NicknameRules`：`clean` / `normalize` / `snapshot` / 按码点截断 / `buildTaggedName` | 0.3 天 |
| 3 | comment-service | 三处硬编码 64 改调 `NicknameRules.snapshot`（含 emoji 代理对修复） | 0.3 天 |
| 4 | user-service | 黑名单 Mapper + 匹配服务 + 自动收录 | 0.3 天 |
| 5 | user-service | `register` / `updateOwnProfile` 接入清洗、黑名单、疑似标记校验 | 0.3 天 |
| 6 | user-service | `resetNickname`：生成名 + 条件更新 + 踢人 + 收录 + 审计 + 升级制 | 0.8 天 |
| 7 | user-service | 通知文案按类型分支 | 0.1 天 |
| 8 | admin | 接口封装、行内按钮、确认框、长昵称省略 | 0.4 天 |
| 9 | admin | 昵称黑名单页（列表/新增/启停/删除） | 0.5 天 |
| 10 | 用户端 | 评价区、讨论楼长昵称省略（两处样式） | 0.1 天 |
| 11 | 测试 | 81 字边界、emoji、重复提交幂等、黑名单变体、并发 409、升级制、降级、跨服务联调 | 0.6 天 |
| 12 | 文档 | 本文档落地记录、`ADMIN_ROLE_SYSTEM_ADMIN.md` §4.7/§6.7、`PENDING_TASKS` B5 | 0.2 天 |

合计约 4–4.5 人日。比 v2 多的 0.7 天全在"扩列宽 + 改三处截断"上——这是"原名完整保留"必须付的成本，省不掉。

---

## 十、明确不做

| 项 | 原因 |
|---|---|
| 处置名截断原名 | 截断会让处置名与举报截图对不上；列宽扩容的成本远低于长期排查成本 |
| 处置名打码（保留首字其余 `＊`） | 与历史快照、举报证据对不上；要"清除"就退回 `用户+userNo`，不要打码 |
| 昵称黑名单用精确匹配 | 挡不住 `原名#hash`（本方案自己的产物）、`原名！`、全角混写 |
| 用户自助昵称放宽到 128 字 | 会放开伪造处置标记与撑破布局两条风险 |
| 处置后禁止改昵称的冷却期 | 与 2026-12-01 已否决并回滚的 `content_restricted` 同源，会重新制造第三种账号状态 |
| 读时按 `user_id` 覆盖昵称 | 公开评价列表是高频读路径，为低频处置引入每行查询或批量 RPC，违背快照设计 |
| 历史快照回溯（本期） | 见 §3.7：改名含原名，回溯只多个后缀，不解决外显问题 |
| 定时扫描/补偿任务 | 低频人工动作，靠"再点一次"重试即可 |
| 预置违规词库 | 词表强依赖本校场景，凭空塞一批只制造误伤 |
| 违规昵称自动识别 | 判定属于人工职责；自动判定误伤不可控，且与举报入口（B6）是两件事 |
| 处置结果强制通知本人 | 只有 `WARN` 发通知，与头像一致；封禁通过登录失败自然感知 |

---

## 十一、验收清单

| 检查项 | 期望结果 |
|---|---|
| 处置普通昵称 | 变为「原名#16位小写hex」，原名一字不改；账号所有端下一次请求 401；重新登录后显示新昵称 |
| 原名 64 字 | 处置名 81 字，完整落库，`SELECT CHAR_LENGTH(username)` 返回 81 |
| 原名含 emoji | 不劈开代理对，落库后用 `HEX()` 校验字节完整 |
| 原名本身已带 `#16位hex` | 剥旧后缀再加新后缀，结果只有一个 `#` |
| 处置后发一条评论 | `comments.author_name` 落 81 字完整值，hash 未被截断 |
| 处置后发一条档口评价 / 一条讨论回复 | 同上，`author_name` 完整 |
| 处置后发一条聊天消息 | `sender_name` 完整（若聊天在用） |
| 连续处置两次 | 第二次识别为重复提交或 409，不新增前科、hash 不被二次更换 |
| 处置后原昵称入黑名单 | `nickname_blacklist` 出现 `source=RESET` 记录 |
| 用户改回原名 | 409「昵称包含不允许使用的词语」 |
| 用户改成处置名 | 409（包含匹配生效） |
| 用户改成 `原名 ！`（含全角空格） | 409（规范化去空白后命中） |
| 用户改名为 `某某#a3f9c2e17b4d806` | 409「该昵称格式不可用」 |
| 用户改名为完全无关的正常昵称 | 成功 |
| 用户提交 81 字昵称 | 400（用户侧上限仍是 64） |
| 昵称输入 `小 明` | 保存为 `小明` |
| 昵称输入全角空格 / 零宽字符 | 全部清除，无残留不可见字符 |
| 昵称输入纯空格 | 400「昵称格式不正确」 |
| 「小 明」与已存在的「小明」 | 409「昵称已被使用」 |
| 黑名单词条重复录入（含空格变体） | 409「词条已存在」 |
| 误收录词条停用后 | 该词可正常使用，已有昵称不受影响 |
| 自定义 replacement | 按传入值改名；长度非法 400；被占用 409；管理员豁免黑名单 |
| 对本人执行 | 403，按钮已置灰 |
| 30 天内第一次 | 记 `WARN`，收站内信（含新昵称与 24 小时要求），账号未封 |
| 30 天内第二次 | 记 `AUTO_BAN_7D`，封禁 7 天，登录被拒，到期自动恢复 |
| 已永久封禁账号再处置 | 降级 `WARN`，不覆盖永久封禁 |
| 最后一个启用的系统管理员 | 降级 `WARN`，不产生"无人可管理" |
| 迁移顺序 | 先三库迁移、再发代码；旧库上跑新代码不出现 `Data too long` |
| 昵称不参与登录 | 改名后仍可用原 `user_no` / 邮箱正常登录 |
| 历史内容 | 仍显示处置前的短昵称（本期不回溯，符合快照语义） |
| 长昵称展示 | 管理端列表、评价区、讨论楼均省略号截断，悬停可看全名，不撑破布局 |

---

## 十二、与既有文档的关系

- `VIOLATION_MODERATION_PLAN.md`：升级制、封禁语义、通知降级的母方案，本文件只做类型扩展与长度扩容，不重复设计。
- `ADMIN_ROLE_SYSTEM_ADMIN.md` §4.7 / §6.7：昵称处置当前记为"无接口"，落地后改为"已实现（重置为 原名#16位标记 + 自动入黑名单）"，并把 §6.7 的 B5 从缺口表移除；黑名单页补进 §3 页面清单。
- `PENDING_TASKS.md` B5：本方案即其落地路径，实施完成后标记关闭。

**本文代码结论均来自静态阅读**：`UserServiceImpl#register/updateOwnProfile/resetUserAvatar`、`UserModerationAdministrationController`、`JwtTokenService`、`UserMapper#selectByUsername`、`CommentServiceImpl:155`、`WindowReviewServiceImpl:150`、`ReviewDiscussionServiceImpl:78/796`、`V1/V5/V16`、`comment_db V1/V2/V6`、`notification_db V2`。未做接口调用验证。待确认两项：§3.7 历史快照是否彻底不做、§3.2 末尾"违规文本继续外显"是否可接受。
