# JMeter 压测计划

## 登录模块文件（已写好，因验证码为一次性且需预置，暂不执行）

| 文件 | 作用 |
|---|---|
| `login-load-test.jmx` | 登录压测计划，只依赖 JMeter 核心组件，不需要插件 |
| `seed_captcha.py` | 预置 Redis 验证码并生成 `captcha.csv`，仅用 Python 标准库 |
| `accounts.csv.example` | 测试账号模板，复制为 `accounts.csv` 后填真实账号 |

## 菜单浏览模块文件（推荐先跑）

| 文件 | 作用 |
|---|---|
| `menu-browse-load-test.jmx` | 浏览压测计划：餐厅列表 → 窗口列表 → 随机窗口菜单 |
| `clear_menu_cache.py` | 清空菜单相关 Redis 键，用于跑冷缓存轮次 |

## 两个必须先知道的限制

**1. 必须直连 auth-service（默认 9094），不要走网关。** 网关 `/api/auth/**` 对登录单独限流：令牌桶容量 50、每秒补充 1 个、每次登录消耗 10 个令牌，也就是先放行 5 次、之后约 10 秒 1 次。走网关压测只会得到大量 429，测不出服务容量。

**2. 登录强制验证码，无法在 JMeter 里识别图片。** `LoginRequest` 的 `captchaId` 和 `captchaCode` 都是必填；答案只存在 Redis 的 `auth:captcha:<captchaId>` 键中，校验用 GETDEL 一次性消费，生成接口还按来源 IP 限制每分钟 20 次。所以这里用 `seed_captcha.py` 按服务相同格式预置答案，再由 JMeter 逐行取用。验证码校验本身（GETDEL、大小写忽略、一次性消费）仍然是真实链路，只是跳过了图片生成与肉眼识别。

不要把这套脚本用于生产环境。预置答案等价于人工绕过图片识别。

## 运行步骤

在 `jmeter/` 目录下操作，相对路径都以此目录为基准。

**1. 准备账号**

```bash
cp accounts.csv.example accounts.csv
```

填入真实账号，格式为 `用户号或邮箱,密码`，无表头、UTF-8、逗号分隔。要求：

- 账号已验证邮箱，否则登录只返回 `emailVerificationRequired`，不签发 Token，断言会失败
- 账号未被锁定：连续失败 5 次会锁定 15 分钟；成功登录会清零失败计数
- 用户号是 10 位数字，也可以用注册邮箱（登录时会统一转小写）

**2. 预置验证码**

```bash
python seed_captcha.py --count 2000 --ttl 600 --out captcha.csv
```

`--count` 必须不少于本轮压测的总请求数，验证码用一条少一条；用完时 ThreadGroup 会直接停止线程，不会拿空值继续打。`--ttl` 要大于压测持续时间。

估算方式：`count ≈ 并发线程数 × 持续时间(秒) ÷ 平均响应时间(秒) × 1.2`。例如 20 线程、60 秒、单请求约 0.1 秒，约需 14400 条。不确定时宁可多预置。

Redis 默认 `127.0.0.1:9096`，密码取环境变量 `REDIS_PASSWORD`，未设置时用开发默认值。改地址用 `--host` / `--port`。加 `--dry-run` 只生成 CSV、不连 Redis，可用于检查脚本。

**3. 执行压测**

```bash
jmeter -n -t login-load-test.jmx -l result.jtl \
  -Jthreads=20 -Jramp=10 -Jduration=60 \
  -Jaccounts.file=accounts.csv -Jcaptcha.file=captcha.csv
```

常用参数：

| 参数 | 默认 | 说明 |
|---|---|---|
| `-Jhost` | 127.0.0.1 | auth-service 地址 |
| `-Jport` | 9094 | auth-service 端口 |
| `-Jthreads` | 20 | 并发用户数 |
| `-Jramp` | 10 | 起线程耗时（秒） |
| `-Jduration` | 60 | 持续时间（秒） |
| `-Jaccounts.file` | accounts.csv | 账号文件 |
| `-Jcaptcha.file` | captcha.csv | 验证码文件 |
| `-Jexport.tokens` | false | 设为 true 时把 `account,accessToken` 追加到 tokens.csv，供后续模块压测复用 |
| `-Jtokens.file` | tokens.csv | Token 输出路径 |

GUI 里直接打开 JMX 也可以，左侧「用户定义的变量」已用 `${__P(...)}` 接好上述参数。

## 看什么结果

聚合报告给出 Average、Median、90%/95%/99% Line、Throughput 和错误率。断言有三条：HTTP 200、业务码 `COMMON_000`、响应含 `accessToken`，任一失败都计入错误。

排错时把「察看结果树（排错时启用）」改为启用，不要在高并发下开着它跑完整轮次。

常见失败原因：

| 现象 | 原因 |
|---|---|
| `COMMON_400` 验证码错误或已过期 | 验证码被重复使用、TTL 过期、或 Redis 里预置值与服务期望不一致 |
| `COMMON_429` 登录失败次数过多 | 账号密码写错累计 5 次被锁 15 分钟；或误走网关触发登录限流 |
| `COMMON_401` 账号或密码错误 | 账号写错，或密码被改过 |
| 响应无 `accessToken` | 邮箱未验证，或账号处于注销冷静期 |
| HTTP 503 用户服务暂时不可用 | user-service 未启动或调用失败 |

## 已知边界

- 本计划只测登录主链路，不含 `GET /auth/captcha` 的图片生成开销和 IP 限流
- 多个虚拟用户复用同一账号时共享失败计数，但成功登录会清零，使用正确密码不受影响
- 登录会写审计日志和 Redis 会话数据，压测后按需清理
- 账号密码以明文放在 CSV 中，仅限本地测试文件，不要提交真实凭据

---

# 菜单浏览压测

## 测什么

三个接口串成一条顾客浏览路径，全部为只读请求：

1. `GET /products/restaurants` — 启用餐厅列表（每次查库）
2. `GET /products/windows` — 启用窗口列表（Redis 缓存 `product:windows:active:v4`）
3. `GET /products/windows/{windowId}/menu` — 随机窗口菜单（Redis 缓存 `product:menu:window:v5:<id>`，击穿时按窗口加分布式锁重建）

窗口 ID 从第二个响应的 `$.data[*].windowId` 中随机取一个，因此数据库里至少要有**一个启用中的窗口和菜品**，否则第三个请求会拿到默认 ID 0 并返回 400。

## 需要启动的服务

| 组件 | 端口 | 用途 |
|---|---|---|
| Nacos | 9097 | 服务发现 |
| MySQL | 9095 | 餐厅、窗口、菜品数据 |
| Redis | 9096 | 窗口列表与菜单缓存、空值标记、重建锁 |
| product-service | 9093 | 被测服务 |

不需要 auth-service 参与压测，Token 提前手动取得即可；也不需要网关。

## 运行步骤

**1. 准备 Token。** 用浏览器或 Postman 手动登录一次学生账号，从响应里复制 `data.accessToken`（需要 `CUSTOMER` 角色）。三种传入方式任选其一：

- **图形界面直接填**：打开 JMX → 左侧「测试计划」→「用户定义的变量」→ 找到 `TOKEN` 行，把「值」列里的 `${__P(token,${__env.JMETER_TOKEN,})}` 整串替换成粘贴的 Token。改完不要保存 JMX，避免把 Token 写进文件。
- **命令行属性**：不动 JMX，执行时加 `-Jtoken=eyJ...`。
- **环境变量**：先设置 `JMETER_TOKEN`，执行时不加 `-Jtoken` 也会自动取到（见下方命令）。

`TOKEN` 的取值优先级：GUI 里直接填的值 > `-Jtoken` > 环境变量 `JMETER_TOKEN`。Token 过期或被登出撤销后，重新登录取新值即可。

**2. 单点冒烟。** 先 1 线程 1 次，确认三个请求都返回 `COMMON_000`。Token 无效时 `ProductMenuController` 的类级 `@PreAuthorize("hasRole('CUSTOMER')")` 会直接返回 403。

**3. 冷缓存轮。** 先清缓存再跑：

```bash
python clear_menu_cache.py
jmeter -n -t menu-browse-load-test.jmx -l menu-cold.jtl \
  -Jthreads=20 -Jramp=10 -Jduration=60
```

**4. 热缓存轮。** 不改任何数据，紧接着用同样参数再跑一次，结果写到 `menu-warm.jtl`。布隆过滤器不会被清掉，两轮的差异主要来自菜单与窗口列表缓存。

**5. 对比。** 聚合报告按三行分别看（报告标签就是三个请求名）：

- 冷缓存轮的「窗口菜单」应该明显慢于热缓存轮，这是回源查询与重建锁的成本
- 热缓存轮 QPS 应上升、P95 应下降；若两轮几乎一样，说明缓存没命中，要查 Redis 键和日志
- 冷缓存轮错误率应为 0；若出现失败，重点看分布式锁重建路径

## 参数与环境变量

命令行参数：`-Jhost`、`-Jport`（默认 9093）、`-Jthreads`、`-Jramp`、`-Jduration`、`-Jtoken`。

不传 `-Jtoken` 时，JMeter 会读操作系统环境变量 `JMETER_TOKEN`：

```bash
# Git Bash / Linux / macOS
export JMETER_TOKEN="eyJ..."
jmeter -n -t menu-browse-load-test.jmx -l menu-cold.jtl -Jthreads=20 -Jduration=60

# Windows CMD
set "JMETER_TOKEN=eyJ..."
jmeter -n -t menu-browse-load-test.jmx -l menu-cold.jtl -Jthreads=20 -Jduration=60

# Windows PowerShell
$env:JMETER_TOKEN = "eyJ..."
jmeter -n -t menu-browse-load-test.jmx -l menu-cold.jtl -Jthreads=20 -Jduration=60
```

直接传参也可以，优先级更高：

```bash
jmeter -n -t menu-browse-load-test.jmx -l menu-cold.jtl -Jtoken=eyJ... -Jthreads=20 -Jduration=60
```

注意：`-J` 设置的是 **JMeter 属性**，不是操作系统环境变量；`JMETER_TOKEN` 才是环境变量。两者都为空时请求会带上 `Bearer ` 空值，直接 403。

## 已知边界

- 压测只读，不会污染业务数据；但冷缓存轮并发重建会给 MySQL 带来真实查询压力
- `clear_menu_cache.py` 使用 `KEYS` 扫描，只适合开发环境
- 本计划不测搜索接口，也不测下单
- 在 GUI 里填 Token 后不要保存 JMX，否则 Token 会写进文件；命令行或环境变量方式不会落盘
