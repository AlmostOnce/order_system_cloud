# 错误码设计与跨服务传递规范

> 状态：阶段 0 / 阶段 1 已实施，阶段 2 部分实施（详见 §5、§10）
> 编写日期：2026-12-01
> 依据：全仓静态扫描（892 个 Java 文件、38 个 Feign 客户端）+ Sentinel 字节码验证
> 相关：`oreder_sys_cloud_admin/src/api/http.ts`、`docs/architecture/api/API_DOCS.md`

---

## 0. 结论

错误码体系**骨架完整、血肉缺失**，真正的断点在跨服务调用这一层。

1. **契约层是好的**。`ErrorCode` 接口、`BusinessException`、`ApiResponse`、`GlobalExceptionHandler` 四件套齐备，设计方向没有问题，不需要推翻重来。
2. **只有一个码在真正工作**。640 处业务失败共用 8 个通用码，`CONFLICT` 一个码承载 82 种不同语义。唯一的业务码 `StockErrorCode` 只用了 5 次。
3. **跨服务调用是漏得最狠的地方**。38 个 Feign 客户端里，只有 stock 和 coupon 两个能拿到下游的完整业务码（对应 4 个内部接口方法），其余 36 个都会丢码或变成 HTTP 500。
4. **缺的是一个能承载任意下游码的类型**。系统里没有 `RemoteErrorCode` 的等价物，导致每个调用方只能自己写「按 HTTP 状态反推通用码」，全仓已出现 5 套重复实现。

改造建议分三步：先补 `RemoteErrorCode` + 全局 `ErrorDecoder`（解决跨服务），再收敛 `resolveHttpStatus`（解决出口），最后按域建业务码（解决粒度）。

---

## 1. 现状盘点

### 1.1 错误码资产

| 类型 | 文件 | 码值 | 数量 |
|---|---|---|---|
| 通用错误码 | `common-core/.../error/CommonErrorCode.java` | `COMMON_400` ~ `COMMON_503` | 8 个（另含 `SUCCESS`） |
| 业务错误码 | `stock-api/.../error/StockErrorCode.java` | `STOCK_409_01` 等 | 3 个 |

全仓**只有这 2 个类实现 `ErrorCode`**。没有动态错误码、没有远程错误码、没有任何能承载「非预定义码」的类型。

> 本节是改造前的盘点，保留用于对照。当前码表见 §10.3、§10.4、§10.7；`RemoteErrorCode` 已于阶段 0 引入。

码值格式约定（从 `StockErrorCode` 归纳）：

```
COMMON_400          通用码 = COMMON_ + HTTP状态
STOCK_409_01        业务码 = 域_HTTP状态_序号
```

**业务码的码值里已经编码了 HTTP 状态**，这是设计者的明确意图。但当前 `resolveHttpStatus` 完全没利用这个信息——它只做 9 个 `COMMON_xxx` 的字符串相等判断，其他一律返回 500。

### 1.2 两个必须分开看的边界

这是本系统的关键结构，混在一起讨论会得出错误结论：

| 边界 | 方向 | 代码位置 | 职责 |
|---|---|---|---|
| **对外响应** | 服务 → 客户端 | `GlobalExceptionHandler.resolveHttpStatus` | 业务码 → HTTP 状态 + `ApiResponse` |
| **服务间调用** | 服务 → 服务 | Feign 解码阶段（当前**没有实现**） | 下游 `ApiResponse.code` → 上游异常 |

第一层有实现但覆盖不全；第二层**完全没有实现**。

### 1.3 跨服务调用的实际情况

38 个 `@FeignClient` 中，7 个配了 `fallbackFactory`，其余 31 个是裸调用。全仓**没有任何 `ErrorDecoder` 实现**。

下游业务失败后，上游拿到的东西分五种情况：

| # | 处理方式 | 典型位置 | 上游拿到 | 原码 | 原文案 |
|---|---|---|---|---|---|
| 1 | 内接口 try-catch 转 200 + 业务码 | `StockInternalController.deduct/restore`<br>`CouponInternalController`（2 处） | 正常响应体 | ✅ 完整 | ✅ 完整 |
| 2 | 解析异常体 + 透传 message | `PaymentServiceImpl.extractFailureMessage` | `BusinessException` | ⚠️ 按 HTTP 状态反推成通用码 | ✅ 保住 |
| 3 | 解析异常体 + 查本地枚举表 | `EmailOwnershipServiceImpl.failure()`<br>`PasswordRecoveryServiceImpl`（同款） | `BusinessException` | ⚠️ 查到才用，查不到丢弃 | ✅ 保住 |
| 4 | 按异常子类/状态码硬编码映射 | `SupportTicketServiceImpl`（3 处）<br>`OrderReviewServiceImpl`<br>`PurchaseVerifierImpl`<br>`CartServiceImpl`<br>`OrderServiceImpl` | `BusinessException` | ⚠️ 语义近似 | ❌ 重写为通用文案 |
| 5 | 一律降级 | `SupportScopeServiceImpl`<br>`PaymentServiceImpl.queryOrderInternal`<br>其余裸调用 | `SERVICE_UNAVAILABLE` 或 `FeignException` | ❌ 全丢 | ❌ 全丢 |

**方式 2、3、4 是同一个需求的三次独立手写。** 这说明「把下游业务失败转成上游业务异常」是真实需求，只是缺一个统一实现。

具体看方式 3 的局限（`EmailOwnershipServiceImpl.java:123`）：

```java
private BusinessException failure(String code, String message) {
    for (var error : CommonErrorCode.values())
        if (error.code().equals(code))
            return new BusinessException(error, message == null || message.isBlank() ? "邮箱验证失败" : message);
    return unavailable();   // ← 非通用码在这里被丢弃，变成「服务暂不可用」
}
```

它已经拿到了下游的 `code`，但因为没有一个能承载任意码的类型，只能在本地 9 个枚举值里查表，查不到就**把码丢掉**。这正是缺 `RemoteErrorCode` 的直接证据。

### 1.4 方式 5 的两个真实案例

**案例 A：订单不存在被提示成服务故障**

- `OrderInternalController.java:98` 抛 `NOT_FOUND`「订单不存在」
- `PaymentServiceImpl.java:620-624` 接收：

```java
} catch (FeignException exception) {
    throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "订单服务暂时不可用");
}
```

404 和网络超时被同等对待。用户支付一个不存在的订单，看到的是「服务暂时不可用」。

**案例 B：退款回补冲突变成 500**

- `StockRefundInternalController.restore` 直接返回，**没有 try-catch**（同一个类的 `deduct` 有）
- `StockRefundServiceImpl` 抛 `CONFLICT`「回补超过原订单剩余扣减数量」
- `StockRefundClient` 无 fallback、无 ErrorDecoder → `FeignException` 冒到 `OrderRefundTask`
- 最终兜底为 `COMMON_500`「系统内部异常」

---

## 2. 关键验证：Sentinel 会吞掉业务异常

这一条决定了方案怎么设计，必须实测而非推理。

### 2.1 配置现状

`spring-cloud-alibaba 2025.0.0.0`，4 个服务显式开启 `feign.sentinel.enabled: true`：auth、cart、order、product。

### 2.2 字节码证据

反汇编 `SentinelInvocationHandler.invoke`（`spring-cloud-starter-alibaba-sentinel-2025.0.0.0.jar`）：

```
Exception table:
   from    to  target type
    215   243   261   Class java/lang/Throwable

261: astore 10                                   // 捕获 Throwable
265: BlockException.isBlockException(ex)
268: ifne 278                                    // 是限流异常 → 跳过错误指标
271: Tracer.traceEntry(ex, entry)
278: aload_0; getfield fallbackFactory
282: ifnull 357                                  // 没有 fallback → 357: athrow 原样抛
304: FallbackFactory.create(Throwable)           // 有 fallback → 无条件接管
336: areturn                                     // 返回降级结果
```

**结论：捕获类型是 `Throwable`，不是 `BlockException`。** 只要客户端配了 `fallbackFactory`，任何异常——包括 `ErrorDecoder` 抛出的 `BusinessException`——都会被 `create(ex)` 接管并返回降级结果，原异常不会重新抛出。

### 2.3 对方案的影响

如果只加 `ErrorDecoder` 而不处理 fallback，7 个配了 fallback 的客户端（stock、order、product、coupon、window、user scope、user service）会把业务码重新降级成「服务暂时不可用」，等于白做。

`SentinelInvocationHandler` 不区分「业务失败」和「基础设施故障」，这个判断必须由我们自己在 `fallbackFactory` 里做。

---

## 3. 问题清单

按严重度排序。**P0 为当前会向用户展示错误信息的缺陷**。

### P0

| # | 问题 | 位置 | 影响 |
|---|---|---|---|
| 1 | 订单不存在提示为「订单服务暂时不可用」 | `PaymentServiceImpl:620` | 用户无法判断是订单问题还是系统故障 |
| 2 | 退款回补业务失败降级为 500 | `StockRefundInternalController.restore` | 店主看到「系统内部异常」，无法自助处理 |
| 3 | 前端丢弃 409 的业务文案 | `http.ts:86` | 后端 105 处 `CONFLICT` 的自定义文案，绝大多数到界面变成「数据状态已变化」 |

第 3 条的机制（`http.ts:83-88`）：

```ts
if (error.status === 409) return messages.conflict ?? '数据状态已变化，请刷新后重试。'
if (error.message) return error.message      // ← 409 在上一步已 return，这行走不到
```

53 个调用点中只有少数显式覆盖了 `conflict`，其余全部落到默认文案。

### P1

| # | 问题 | 数据 |
|---|---|---|
| 4 | 业务失败共用 8 个码，语义严重过载 | `CONFLICT` 105 处 / 82 种语义<br>`BAD_REQUEST` 193 处 / 169 种<br>`NOT_FOUND` 77 处 / 31 种<br>`SERVICE_UNAVAILABLE` 119 处 / 74 种 |
| 5 | 跨服务调用无统一的错误码传递机制 | 38 个客户端，仅 stock / coupon 完整，36 个丢失 |
| 6 | 5 套重复的「HTTP 状态 → 通用码」映射 | payment、auth×2、support×3、comment×3 |
| 7 | 14 个服务只有 1 个有业务错误码 | 仅 `stock-api`；其余各服务的 `BusinessException` 全部指向 `CommonErrorCode` |
| 8 | `resolveHttpStatus` 不认业务码 | 非 `COMMON_xxx` 一律 500，业务码里的状态段被忽略 |

### P2

| # | 问题 | 数据 |
|---|---|---|
| 9 | 无集中错误码登记处 | 新加码时无法确认是否撞码 |
| 10 | `docs/architecture/api/API_DOCS.md` 无错误码清单 | 两个前端都无法查阅可用码 |
| 11 | `GlobalExceptionHandlerTest` 只覆盖 4 个通用码 | 自定义码映射无测试保护 |
| 12 | 244 处裸异常无错误码 | `IllegalStateException` 158 处、`IllegalArgumentException` 86 处 |
| 13 | 600+ 条错误文案硬编码在 Java 中 | 改文案需重新打包 |

### 关于上次 ponytail 扫描的修正

上一轮扫描报告中的 **#1「库存不足被提示成服务不可用」是误报**，已撤回。

原因：`StockInternalController.deduct` 有 `catch (BusinessException)`，把业务失败转成 **HTTP 200 + 业务码** 返回，Feign 正常解码，`OrderServiceImpl` 直接拿到 `STOCK_409_01` 并提示「库存不足，请调整购买数量」。这条链路是正确的，`resolveHttpStatus` 根本没被走到。

误报原因是未读 Controller 层就下结论。本文件的 P0-#1、P0-#2 是复核后重写的，均已追到 Controller 实际代码。

---

## 4. 目标设计

### 4.1 总体原则

1. **一个码只表达一种失败原因**。调用方应该能靠 `code` 做分支，而不是靠匹配文案。
2. **错误码分三层**，各有明确职责：

| 层 | 类型 | 使用场景 | 举例 |
|---|---|---|---|
| 通用层 | `CommonErrorCode` | 与业务无关的请求/认证/系统问题 | `COMMON_400` |
| 业务层 | `XxxErrorCode`（各域自建） | 本域特有的业务拒绝 | `ORDER_409_03` |
| 远程层 | `RemoteErrorCode` | 承载从下游服务原样带回的码 | 由 `ErrorDecoder` 动态构造 |

3. **业务失败走 4xx，基础设施故障走 5xx**。用户能处理的用 4xx，用户不能处理的用 5xx。
4. **跨服务原样透传**。上游不得把下游的业务码改写成自己的通用码。

### 4.2 码值规范

```
通用：COMMON_{HTTP状态}              例：COMMON_404
业务：{域}_{HTTP状态}_{序号}          例：ORDER_409_03、STOCK_409_01
```

- 域名为大写下划线，与服务名对应但可更细（`STOCK` / `ORDER` / `COUPON` / `USER`）
- 序号从 `01` 起，同一域同一状态内不重复
- **状态段必须与 `httpStatus()` 返回一致**，这条由单测强制

### 4.3 `ErrorCode` 增加 `httpStatus()`

给接口加一个 `default` 方法，零破坏性：

```java
public interface ErrorCode {
    String code();
    String message();

    /**
     * 该错误码对应的 HTTP 状态码。
     *
     * @return 状态码；0 表示未声明，由异常处理器兜底
     */
    default int httpStatus() {
        return 0;
    }
}
```

`CommonErrorCode` 各值显式返回 `400/401/403/404/409/429/500/503`，`StockErrorCode` 返回 `409/404/409`。

好处：`resolveHttpStatus` 从 60 行 if-else 塌缩成 5 行，且业务码里的状态段有了单一事实来源。

### 4.4 `RemoteErrorCode`

放在 `common-core/error` 下，**不可变、无枚举**：

```java
public final class RemoteErrorCode implements ErrorCode {

    private final String code;
    private final String message;
    private final int httpStatus;

    private RemoteErrorCode(String code, String message, int httpStatus) { ... }

    public static RemoteErrorCode of(String code, String message, int httpStatus) { ... }

    @Override public String code() { return code; }
    @Override public String message() { return message; }
    @Override public int httpStatus() { return httpStatus; }
}
```

设计要点：

- `code` 保持下游原值，**不做任何改写**，上游和下游的码表完全一致
- `httpStatus` 取下游响应的真实状态，不靠解析码值字符串猜测
- 不实现 `equals/hashCode`——它就是过路载体，不做集合键

### 4.5 全局 `ErrorDecoder`

放在 `common-web/web/feign` 下，由所有服务通过自动配置获得：

```java
public class RemoteErrorDecoder implements ErrorDecoder {

    private final ObjectMapper objectMapper;
    private final ErrorDecoder defaultDecoder = new ErrorDecoder.Default();

    @Override
    public Exception decode(String methodKey, Response response) {
        int status = response.status();
        // 只有 4xx 才可能是业务拒绝；5xx 是基础设施故障，交回 fallback 处理
        if (status < 400 || status >= 500) {
            return defaultDecoder.decode(methodKey, response);
        }
        try {
            String body = new String(
                    response.body().asInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
            ApiResponse<?> parsed = objectMapper.readValue(body, ApiResponse.class);
            if (parsed.getCode() != null && !parsed.getCode().isBlank()) {
                return new BusinessException(
                        RemoteErrorCode.of(parsed.getCode(), parsed.getMessage(), status));
            }
        } catch (Exception ignore) {
            // 响应体不是 ApiResponse，退回默认解码
        }
        return defaultDecoder.decode(methodKey, response);
    }
}
```

三个关键判断：

1. **只处理 4xx**。5xx 保持 `FeignException`，让 `fallbackFactory` 继续负责「服务不可用」的降级语义。否则数据库宕机会被包装成业务错误。
2. **解析失败必须退回默认解码**，不能把畸形响应体当成业务失败。
3. **不改写码**，下游给什么就带什么。

注册方式：每个服务的主配置类加一个 `@Bean`（不加 `@Configuration` 注解以免被组件扫描重复注册）：

```java
@Bean
public ErrorDecoder remoteErrorDecoder(ObjectMapper objectMapper) {
    return new RemoteErrorDecoder(objectMapper);
}
```

Feign 允许通过 `@Bean ErrorDecoder` 覆盖默认实现。

### 4.6 与 Sentinel fallback 的协作

这是最容易做错的地方。`fallbackFactory` 必须在**非业务异常**时才降级。

实现上没有逐个方法判断，而是在 `create` 方法开头**判断一次**——因为 `create` 返回的客户端只在非业务异常时才会被使用，且 `create` 抛出的异常会直接冒泡给调用方（`SentinelInvocationHandler` 的 fallback 调用不在其 try 块内）：

```java
@Override
public StockServiceClient create(Throwable cause) {
    // 业务拒绝必须原样抛回，不能被降级成「服务不可用」
    BusinessExceptions.rethrowIfBusiness(cause);

    log.error("调用 stock-service 库存内部接口失败", cause);
    return new StockServiceClient() { /* 正常降级实现 */ };
}
```

工具方法放在 `common-core`（api 模块已依赖它，不该反向依赖 common-web）：

```java
public static void rethrowIfBusiness(Throwable cause) {
    if (cause instanceof BusinessException businessException) {
        throw businessException;
    }
}
```

之所以不做成返回值，是因为语义是「有条件中断」，不是「计算结果」。

**需要改的 7 个 `fallbackFactory`**：

| 文件 | 所在模块 |
|---|---|
| `StockServiceClientFallbackFactory` | `stock-api` |
| `OrderServiceClientFallbackFactory` | `order-api` |
| `ProductServiceClientFallbackFactory` | `product-api` |
| `WindowInternalClientFallbackFactory` | `product-api` |
| `CouponServiceClientFallbackFactory` | `coupon-api` |
| `UserServiceClientFallbackFactory` | `user-api` |
| `UserScopeInternalClientFallbackFactory` | `user-api` |

注意：`UserServiceClientFallbackFactory` 当前对 `authenticate` 单独识别 401，这段逻辑在加了 `ErrorDecoder` 之后可以简化——401 会被解码成业务异常，走统一的 rethrow 分支。

### 4.7 `resolveHttpStatus` 收敛

```java
private HttpStatus resolveHttpStatus(ErrorCode errorCode) {
    int status = errorCode.httpStatus();
    if (status > 0) {
        return HttpStatus.valueOf(status);
    }
    // 未声明状态的码属于实现遗漏，按系统错误处理并告警
    log.error("错误码 {} 未声明 httpStatus，按 500 处理", errorCode.code());
    return HttpStatus.INTERNAL_SERVER_ERROR;
}
```

**兜底保持 500 而非改成 400**：未声明状态说明代码有遗漏，伪装成客户端错误会掩盖问题。配合一条单测遍历所有 `ErrorCode` 实现，断言 `httpStatus()` 在合法范围，就能保证兜底永不触发：

```java
@Test
void 所有错误码都必须声明合法状态码() {
    Stream.of(CommonErrorCode.values(), StockErrorCode.values())
        .flatMap(Stream::of)
        .forEach(code -> assertTrue(code.httpStatus() >= 400 && code.httpStatus() < 600,
            code.code() + " 未声明 httpStatus"));
}
```

### 4.8 内部接口的表达方式

当前存在两种，需要统一：

| 方式 | 现状 | 优点 | 缺点 |
|---|---|---|---|
| 200 + 业务码 | `StockInternalController.deduct/restore`、`CouponInternalController` | 不会被 Sentinel 吞；Feign 无异常 | 非标准 HTTP 语义；每个方法要手写 try-catch |
| 4xx + `ApiResponse` | 其余全部 | 语义标准；一处 `ErrorDecoder` 全覆盖 | 需处理 Sentinel fallback |

**建议统一到 4xx + `ErrorDecoder`**，理由：

1. 加一个服务时不需要在每个 Controller 写 try-catch，配置一次全局生效
2. HTTP 语义正确，网关、监控、日志平台的 4xx/5xx 统计算得准
3. 已用 `ErrorDecoder` 覆盖 4xx 语义，200+码 的「不被吞」优势不再必要

现有的 4 处 200+码 可以保留不动（行为等价），在后续重构中逐步切换，不需要专门排期。

---

## 5. 改造路径

### 阶段 0：止血（P0，已实施）

| 任务 | 文件 | 说明 | 结果 |
|---|---|---|---|
| 0.1 补 `restore` 的 try-catch | `StockRefundInternalController` | 与 `deduct` 保持一致，业务失败返回 200 + 业务码。**最小改动，不依赖阶段 1** | ✅ 同时补齐中文注释 |
| 0.2 修订单查询的降级 | `PaymentServiceImpl` | catch 里判断状态码：404 → `NOT_FOUND`「订单不存在」 | ✅ 阶段 2 中改为由 decoder 承接，本处收敛为 5xx 兜底 |
| 0.3 修前端 409 文案 | `http.ts` | `messages.conflict ?? (error.message || '...')` | ✅ 403/404 一并处理，补 1 条单测 |

阶段 0 独立可交付，不引入新抽象。

### 阶段 1：建通道（P1，已实施）

| 任务 | 文件 | 结果 |
|---|---|---|
| 1.1 `ErrorCode` 加 `httpStatus()` default 方法 | `common-core/error/ErrorCode.java` | ✅ |
| 1.2 `CommonErrorCode`、`StockErrorCode` 实现 `httpStatus()` | 两个枚举（构造器增加状态参数） | ✅ |
| 1.3 新增 `RemoteErrorCode` | `common-core/error/RemoteErrorCode.java` | ✅ 携带原码/原文案/原状态，不改写 |
| 1.4 新增 `RemoteErrorDecoder` + 自动配置 | `common-web/web/feign/` | ✅ `common-web` 补 `spring-cloud-openfeign-core`（provided） |
| 1.5 `resolveHttpStatus` 改为读 `httpStatus()` | `GlobalExceptionHandler` | ✅ 60 行 if-else 收敛为 5 行 |
| 1.6 7 个 `fallbackFactory` 加业务异常 rethrow | 见 §4.6 表格 | ✅ 在 `create` 开头判断一次 |
| 1.7 补单测：所有码必须声明状态码 | `ErrorCodeConventionTest` × 2 | ✅ 另加 1 条 RemoteErrorCode → 409 的端到端用例 |

**1.1~1.7 是一次原子改动**，缺任何一个都不成立：只加 decoder 不改 fallback → 被吞；只改 resolve 不加 decoder → 业务码传不上来。

### 阶段 2：收敛重复逻辑（P1，部分实施）

| 任务 | 文件 | 结果 |
|---|---|---|
| 2.1 删除 `mapBalanceFailure` + `extractFailureMessage` | `PaymentServiceImpl`（约 50 行） | ✅ 连同 `ObjectMapper` 注入一起移除 |
| 2.2 收敛 auth 的降级翻译 | `EmailOwnershipServiceImpl`、`PasswordRecoveryServiceImpl` | ⚠️ 删除 catch 内的响应体解析；`failure()` 保留，用于 200 + 非成功码的场景 |
| 2.3 收敛状态码硬编码映射 | `SupportTicketServiceImpl`、`OrderReviewServiceImpl`、`PurchaseVerifierImpl` | ⚠️ 仅这 3 处（4 个 catch）；cart / order 的 400 分支**保留** |
| 2.4 删除内接口 try-catch | `StockInternalController`、`CouponInternalController` | ⏸ 未实施，见下 |

两处与本文档初稿不同的判断，都是实施时发现的：

**2.3 未删 cart / order 的 400 分支。** 它们不是「重复的通用映射」，而是业务语义转换：
`CartServiceImpl` 把 400 转成私有的 `QuoteRejectedException`，该类在同一个文件里被 3 处 catch 消费，用于「菜品不可售」与「服务不可用」的分流；`OrderServiceImpl` 把 400 转成带明确文案的 `BAD_REQUEST`。删掉会让这些语义退化，收益是负的。

**2.4 未实施。** `StockInternalController` / `CouponInternalController` 的「200 + 业务码」是当前正常工作的机制，删除后需要端到端验证 Seata 事务与调用方分支，收益仅为代码简化。建议等阶段 1 的运行期验证完成后再评估，不在本次静态改动中动它。

### 阶段 3：细化粒度（P1/P2，按需）

按域建业务错误码，**只做调用方真正需要区分的**，不做全量：

| 优先级 | 域 | 候选码 | 理由 |
|---|---|---|---|
| 高 | order | 状态不允许退款、订单已取消、超过退款期限 | 退款是店主高频操作，需要分流处理 |
| 高 | coupon | 已过期、不满足门槛、已使用、不适用该窗口 | 用户可自行修正 |
| 中 | user | 余额不足、密码错误、账号锁定 | 前端需要不同引导 |
| 低 | comment | 重复评价、未购买 | 提示文案已足够 |

判断标准：**调用方会不会因为码不同而采取不同动作**。不会的就不建。

---

## 6. 前端配合

### 6.1 管理端

`http.ts` 的改动（阶段 0.3 已实施）：

```ts
// 403/404/409 优先使用后端文案，调用方显式覆盖仍然优先
if (error.status === 409) return messages.conflict ?? (error.message || '数据状态已变化，请刷新后重试。')
```

需要注意的事实修正：**`ApiError` 早已有 `code` 字段**，且在 `auth/http.ts:59` 构造时就已从 `envelope.code` 透传，本文件早先版本称「需要新增 code 字段」是错的。页面现在就可以写 `if (e.code === 'ORDER_409_03')`，不需要改请求层。

因此前端唯一缺的是**后端愿意给出细粒度码**，不是通道问题。这也意味着阶段 3 新增业务码后，管理端可立即按码分支，无需前端配套改造。

### 6.2 学生端

`common/http.uts` 的 `HttpResult` 目前没有 `code` 字段，只按 401/403/429 给固定文案。需要补 `code` 透传，否则阶段 3 新增的业务码在移动端无法使用。

---

## 7. 验证清单

阶段 1 完成后必须验证的项目：

| # | 验证项 | 方法 | 期望 |
|---|---|---|---|
| 1 | 业务码能穿过 Feign | 构造库存不足订单 | 上游拿到 `STOCK_409_01`，非 `COMMON_503` |
| 2 | 业务码能穿过 Sentinel | 同上，在开启 `feign.sentinel` 的服务上执行 | 同上（验证 fallback 的 rethrow 生效） |
| 3 | 404 不被降级 | 支付不存在的订单 | 「订单不存在」，非「服务不可用」 |
| 4 | 5xx 仍走降级 | 停掉库存服务后下单 | 「库存服务暂时不可用」 |
| 5 | 响应体畸形不误判 | mock 一个返回 HTML 的 500 | `FeignException`，非业务异常 |
| 6 | 全部错误码有状态 | 跑单测 | 无遗漏 |
| 7 | 前端显示后端文案 | 触发 409（如重复评价） | 显示具体原因，非「数据状态已变化」 |

第 2 项是关键——它是 Sentinel 那个坑的唯一判据，**必须在开启 sentinel 的服务上验**，否则验不出来。

---

## 8. 附录：扫描数据

### 8.1 按服务的业务异常分布

| 服务 | `new BusinessException` 数 |
|---|---|
| user-service | 171 |
| order-service | 110 |
| comment-service | 72 |
| support-service | 50 |
| auth-service | 39 |
| notification-service | 38 |
| product-service | 30 |
| coupon-service | 28 |
| cart-service | 25 |
| payment-service | 24 |
| statistics-service | 22 |
| file-service | 13 |
| common-web | 10 |
| stock-service | 8 |
| **合计** | **640** |

### 8.2 通用码的语义过载

| 码 | 引用次数 | 带自定义文案 | 去重后文案数 |
|---|---|---|---|
| `BAD_REQUEST` | 227 | 193 | 169 |
| `CONFLICT` | 122 | 105 | 82 |
| `SERVICE_UNAVAILABLE` | 139 | 119 | 74 |
| `NOT_FOUND` | 86 | 77 | 31 |
| `FORBIDDEN` | 46 | 26 | 25 |
| `UNAUTHORIZED` | 64 | 44 | 17 |
| `TOO_MANY_REQUESTS` | 22 | 20 | — |
| `INTERNAL_ERROR` | 21 | 18 | — |

### 8.3 `CONFLICT` 的典型语义（前 12 种）

| 文案 | 次数 |
|---|---|
| 反馈状态已变化，请刷新后重试 | 4 |
| 请先绑定并验证邮箱后再申请注销 | 3 |
| 邮箱已被使用 | 3 |
| 该评论已不可操作 | 3 |
| 订单完成后才能评价 | 3 |
| 该评论已变更，请刷新后重试 | 2 |
| 该订单的这道菜已经评价 | 2 |
| 既有扣款金额不一致 | 2 |
| 余额超过可放弃上限 | 2 |
| 昵称已被使用 | 2 |
| 已支付订单缺少菜品明细 | 2 |
| 订单明细金额已变化，无法应用优惠券 | 2 |

这 12 种里，前端需要的处理动作至少分 4 类：重试、跳转绑定、换昵称、提示已评价。全部是 `COMMON_409`，无法区分。

### 8.4 未覆盖范围

本文件基于静态扫描。以下**未验证**：

- 运行时 Feign 解码行为（需启动服务）
- Sentinel 在真实限流触发时的表现（字节码已确认，未实测）
- 学生端 `.uts` 全量调用点（只读了 `common/http.uts`）
- 各服务 `SecurityConfig` 中 401/403 的细节响应

---

## 9. 决策记录

| 项 | 结论 | 依据 |
|---|---|---|
| 是否推翻现有错误码体系 | 否 | 契约层设计正确，缺的是实现覆盖率 |
| 是否给 `ErrorCode` 加 `httpStatus()` | 是，用 default 方法 | 零破坏性，且消除 60 行 if-else |
| 内部接口用 200+码 还是 4xx | 4xx，逐步切换 | 一处配置覆盖全部，语义标准 |
| 5xx 是否也走 ErrorDecoder | 否 | 5xx 是基础设施故障，应保持 fallback 语义 |
| 兜底状态码 | 500 | 未声明状态是实现遗漏，不应伪装成客户端错误 |
| 是否全量建业务码 | 否，按需 | 判断标准：调用方是否会因码不同而动作不同 |

---

## 10. 实施记录（2026-12-01）

### 10.1 改动清单

**新增**

| 文件 | 作用 |
|---|---|
| `common-core/.../error/RemoteErrorCode.java` | 承载下游原码、原文案、原状态 |
| `common-core/.../exception/BusinessExceptions.java` | `rethrowIfBusiness` 降级端口过滤 |
| `common-web/.../feign/RemoteErrorDecoder.java` | 只处理 4xx，解析失败退回默认解码 |
| `common-web/.../feign/RemoteErrorDecoderConfiguration.java` | 按 `@ConditionalOnClass` 注册，覆盖 Feign 默认解码器 |
| `common-web/src/test/.../ErrorCodeConventionTest.java` | 通用码状态一致性 |
| `stock-service/src/test/.../StockErrorCodeConventionTest.java` | 业务码状态段一致性 |

**修改**

| 文件 | 改动 |
|---|---|
| `common-core/.../error/ErrorCode.java` | 加 `default int httpStatus()` |
| `common-core/.../error/CommonErrorCode.java` | 9 个值补状态参数 |
| `stock-api/.../error/StockErrorCode.java` | 3 个值补状态参数 |
| `common-web/pom.xml` | 加 `spring-cloud-openfeign-core`（provided） |
| `common-web/.../handler/GlobalExceptionHandler.java` | `resolveHttpStatus` 改读 `httpStatus()`；未声明状态告警并按 500 |
| 7 个 `*FallbackFactory` | `create` 开头加 `rethrowIfBusiness` |
| `stock-service/.../StockRefundInternalController.java` | 补 try-catch 与完整中文注释 |
| `payment-service/.../PaymentServiceImpl.java` | 删 2 个方法 + `ObjectMapper` 注入；catch 收敛为 5xx 兜底 |
| `auth-service/.../EmailOwnershipServiceImpl.java` | 删 catch 内响应体解析与 `ObjectMapper` |
| `auth-service/.../PasswordRecoveryServiceImpl.java` | 同上 |
| `support-service/.../SupportTicketServiceImpl.java` | 3 个按状态细分的 catch 合并为 1 个 |
| `comment-service/.../OrderReviewServiceImpl.java` | 状态三元表达式收敛 |
| `comment-service/.../PurchaseVerifierImpl.java` | `switch` 状态映射收敛 |
| `oreder_sys_cloud_admin/src/api/http.ts` | 403/404/409 优先用后端文案 |
| `oreder_sys_cloud_admin/src/api/__tests__/http.test.ts` | 加 1 条 409 用例 |

### 10.2 验证结果

| 项 | 方式 | 结果 |
|---|---|---|
| common-core / common-web | `javac` 离线编译 | ✅ 22 个 class |
| stock-api | 同上 | ✅ 21 |
| stock-service | 同上 | ✅ 25 |
| payment-service | 同上 | ✅ 47 |
| auth-service | 同上 | ✅ 33 |
| support-service | 同上 | ✅ 52 |
| comment-service | 同上 | ✅ 90 |
| 通用码约定测试 | JUnit（手动拼接 launcher） | ✅ 2/2 |
| 异常处理器测试（含 RemoteErrorCode → 409） | 同上 | ✅ 5/5 |
| 库存码约定测试 | 同上 | ✅ 1/1 |
| 管理端类型检查 | `vue-tsc --build` | ✅ exit 0 |

### 10.3 阶段 3 第一批：学生端高频失败（2026-12-01 追加）

选择依据：**按「用户曝光量」选域，不按服务划分**。学生端用户基数远大于店主，
且下单链路必经「用券」与「余额支付」，这两处的失败学生每天都会撞到，
并且**能自行修正**（换券、加购、充值、设置支付密码），完全符合 §3 的判断标准。
店主侧的退款/审批失败频率低、且大多需要人工介入，本批不做。

**新增错误码**

| 枚举 | 位置 | 码数 | 说明 |
|---|---|---|---|
| `CouponErrorCode` | `coupon-api/.../error/` | 8 | 已领取、已领完、已用/占用、已过期、未达门槛、不适用窗口、已停用、不可领取 |
| `UserErrorCode` | `user-api/.../error/` | 4 | 余额不足、未设置支付密码、支付密码错误、密码锁定 |

**关键决策：支付密码错误不得用 401**

学生端 `common/http.uts` 的 `sendWithRefresh` 见到 401 就刷新令牌并重放请求。
若「密码输错」返回 401，会被当成「登录过期」处理：既掩盖真实原因，
又白白触发一次令牌轮换。因此 `UserErrorCode` 的支付类错误统一用 409，
并由 `UserErrorCodeConventionTest` 守住这条约束。

**修改**

| 文件 | 改动 |
|---|---|
| `coupon-service/.../CouponServiceImpl.java` | 领券 3 处、锁券 5 处由 `conflict(...)` 改为具体码；`EXPIRED`/`REVOKED` 从合并文案中拆出 |
| `order-service/.../OrderServiceImpl.java` | `applySelectedCoupon` 不再把下游码压平成 3 类通用码，改用 `RemoteErrorCode` 保原码/原文案/原状态；新增 `resolveRemoteStatus` 从码值解析状态 |
| `user-service/.../UserBalanceServiceImpl.java` | 余额不足改用 `BALANCE_NOT_ENOUGH` |
| `user-service/.../PayPasswordServiceImpl.java` | 4 处改用 `PAY_PASSWORD_*`；密码错误从 400 改 409 |
| `order_system_cloud_user/common/http.uts` | `HttpResult` 增加 `code` 字段并透传，页面可按码分支 |

**验证**

| 项 | 结果 |
|---|---|
| 离线编译 coupon-api / user-api / coupon-service / user-service | ✅ 7 / 31 / 32 / 127 个 class |
| 离线编译 order-service `OrderServiceImpl` | ✅ |
| `CouponErrorCodeConventionTest` | ✅ 2/2 |
| `UserErrorCodeConventionTest`（含 401 禁用约束） | ✅ 3/3 |
| `OrderServiceImplTest`（含新增保码用例） | ✅ 13/13 |
| `PayPasswordServiceImplTest` | ✅ 14/14 |
| `UserBalanceServiceImplTest` | ✅ 12/12 |
| `CouponServiceImplTest` | ✅ 21/21 |
| 管理端单测（`vitest run`） | ✅ 5/5 |

**未做**：店主侧退款/审批域的细化码；其余 12 个服务仍无业务码；
`docs/architecture/api/API_DOCS.md` 错误码清单仍未补。

### 10.4 阶段 3 第二批：订单域（2026-12-01 追加）

选订单域的理由与前一批不同：它不是「新增一类失败」，而是**修掉了下单主链路上的一处码丢失**。

**核心问题：库存不足被压成了 `COMMON_409`**

扣库存是学生下单必经的一步，也是最常失败的一步。`stock-service` 早已用
`STOCK_409_01`（库存不足）、`STOCK_404_01`（无库存记录）区分原因，但
`OrderServiceImpl.deductStock` 只看 `SUCCESS` 与 `SERVICE_UNAVAILABLE`，
把其余失败一律压成 `CommonErrorCode.CONFLICT`。结果是：码表里明明有 `STOCK_409_01`，
学生端却永远收到 `COMMON_409`，只能读文案猜「该改数量还是该删菜品」。

同样的压制还在另外两处：取消订单回补库存、取消订单释放优惠券。

**新增错误码** `OrderErrorCode`（`order-api/.../error/`，10 个）

| 码 | 含义 | 前端应做的动作 |
|---|---|---|
| `ORDER_404_01` | 订单不存在或越权 | 退回订单列表 |
| `ORDER_409_01` | 订单已支付或已结束，无法取消 | 改为引导申请售后 |
| `ORDER_409_02` | 订单状态已变化 | 重新拉取订单，不要原地重试 |
| `ORDER_409_03` | 订单已超过支付期限 | 关闭支付面板 |
| `ORDER_409_04` | 当前状态不支持申请退款 | 收起售后入口 |
| `ORDER_409_05` | 已超过完成后 72 小时售后期限 | 收起售后入口（重试永远不会成功） |
| `ORDER_409_06` | 可退款数量不足 | 刷新可退份数 |
| `ORDER_409_07` | 退款状态已变化 | 刷新退款记录 |
| `ORDER_409_08` | 当前订单不能获取取餐码 | 隐藏取餐码区域 |
| `ORDER_409_09` | 全部菜品已退款，无需取餐 | 隐藏取餐码区域 |

**主动不收录的两类**（写进枚举 javadoc，防止后人继续加码）：

1. **取餐码核销失败**。`OrderPickupServiceImpl` 有意让「码不存在」「越权窗口」返回同一条提示，
   防止通过差异响应枚举 6 位取餐码。为它们拆码会直接破坏这层防护，店主读现成文案足够。
2. **金额快照不一致、分摊不守恒、Outbox 与回执不匹配**。属于系统自身缺陷，
   用户无论怎么操作都解决不了，编业务码只会让码表变脏，继续走通用码 + 告警更合适。

**修改**

| 文件 | 改动 |
|---|---|
| `order-api/.../error/OrderErrorCode.java` | 新增，10 个码 |
| `order-service/.../OrderServiceImpl.java` | 扣库存/回补库存/释放券三处改为透传下游码；新增 `remoteFailure` 统一处理「无码失败」（空码会抛 `IllegalArgumentException`，必须退回 503）；订单不存在 4 处、状态冲突、取消已支付、支付超期改用 `OrderErrorCode` |
| `order-service/.../RefundRules.java` | 状态不支持退款、超过 72 小时、可退份数不足改用业务码；金额/份数数据异常保留通用码 |
| `order-service/.../OrderRefundServiceImpl.java` | `requireOne`、退款状态校验改用 `REFUND_STATUS_CHANGED`；`missing()` 改用 `ORDER_NOT_FOUND` |
| `order-service/.../OrderPersistenceServiceImpl.java` | 取餐码不可用、全部已退款改用 `PICKUP_NOT_AVAILABLE` / `ALL_ITEMS_REFUNDED` |
| `payment-service/.../PaymentServiceImpl.java` | 支付超期改用 `PAYMENT_EXPIRED`；非待支付订单改用 `ORDER_STATUS_CHANGED` |
| `order_system_cloud_user/pages/order/detail.uvue` | 取消失败按 `ORDER_409_01/02` 自动刷新；支付失败按 `ORDER_409_03` 收起支付面板 |

**顺带修掉的回归（上一批遗留）**

`PaymentServiceImplTest` 的两个用例在上一批之后**编译不过**：`PaymentServiceImpl`
的构造器已删掉 `ObjectMapper` 参数，测试仍在传。编译失败掩盖了两个真实断言错误：

| 用例 | 原断言 | 实际得到 | 原因 |
|---|---|---|---|
| 余额不足 | `COMMON_409` | `COMMON_503` | 测试用假 `FeignException` 冒充 4xx，而真实链路里 4xx 早已被 `RemoteErrorDecoder` 转成业务异常，只有 5xx 才会进 catch |
| 支付密码锁定 | `COMMON_429` | `COMMON_503` | 同上 |

改为用真实的 `RemoteErrorDecoder` 把构造好的下游响应解析成业务异常，再断言
`USER_409_01` / `USER_429_01`，测试与线上行为一致。

**验证**

| 项 | 结果 |
|---|---|
| 离线编译 order-api / order-service / payment-service | ✅ 1 / 101 / 39 个源文件 |
| `OrderErrorCodeConventionTest`（含 401 禁用约束） | ✅ 3/3 |
| `OrderStatusServiceTest` | ✅ 21/21 |
| `OrderServiceImplTest` | ✅ 13/13 |
| `OrderPersistenceServiceTest` | ✅ 14/14 |
| `OrderPaginationTest` | ✅ 9/9 |
| `OrderMarkOrderPaidTest` | ✅ 4/4 |
| `RefundRulesTest` | ✅ 2/2 |
| `PaymentServiceImplTest` | ✅ 25/25 |
| 学生端 `.uvue` / `.uts` | ⚠️ 无法命令行编译（HBuilderX 托管），需人工确认 |

### 10.5 未验证（需运行时环境）

以下依赖 Nacos / RocketMQ / MySQL / Redis / 服务实例，且项目约定不得运行 Maven，本次只做静态验证：

1. **业务码穿过 Feign**：库存不足下单，上游应拿到 `STOCK_409_01` 而非 `COMMON_503`
2. **业务码穿过 Sentinel**：在开启 `feign.sentinel` 的 order-service 上重跑第 1 项，验证 `rethrowIfBusiness` 生效
3. **404 不被降级**：支付不存在的订单，应提示「订单不存在」
4. **5xx 仍走降级**：停掉库存服务后下单，应提示「库存服务暂时不可用」
5. **畸形响应不误判**：下游返回 HTML 错误页时保持 `FeignException`
6. **前端展示后端文案**：触发 409（如重复评价）应显示具体原因
7. **订单状态冲突**：已支付订单点取消，应返回 `ORDER_409_01` 且学生端自动刷新为「已支付」
8. **退款确定性拒绝**：完成后超过 72 小时申请售后，应返回 `ORDER_409_05`

第 2 项是本次改动最关键的未验证点。静态分析已确认 `SentinelInvocationHandler` 捕获 `Throwable`，但 rethrow 之后的实际传播路径只能在运行时确认。

### 10.6 上线注意

`RemoteErrorDecoderConfiguration` 依赖组件扫描生效，要求服务启动类的 `scanBasePackages` 覆盖 `com.hbue.ordering`。当前 16 个服务均满足；**新增服务时若收窄扫描范围，会静默退回默认解码器**，表现为业务码又变回 `COMMON_4xx`。

### 10.7 阶段 3 第三批：学生端其余高频失败（2026-12-01 追加）

**选批方法**：把学生端能点到的写接口逐个过一遍（注册、加购、改数量、下单、领券、评价、讨论、工单、上传、充值），
对每个失败问一句「学生知道码之后会不会做不同的事」。会 → 建码；不会 → 写清理由留在通用码。

**新增/扩展的码**

| 枚举 | 位置 | 码数 | 覆盖 |
|---|---|---|---|
| `UserErrorCode`（扩展） | `user-api/.../error/` | +2 | 昵称被占用、邮箱被占用 |
| `CartErrorCode`（新增） | `cart-service/.../error/` | 6 | 规格失效、窗口停业、菜品下架、种类上限、数量上限、行已消失 |
| `CommentErrorCode`（新增） | `comment-api/.../error/` | 5 | 已评价、订单未完成、评论不可回复、内容已变更、评价已删除 |

**码表与学生动作**

| 码 | 含义 | 学生端动作 |
|---|---|---|
| `USER_409_10` | 昵称已被使用 | 昵称输入框标红，只改昵称 |
| `USER_409_11` | 邮箱已被注册 | 邮箱下方提示，改邮箱需重新验证 |
| `CART_409_01` | 所选规格已失效 | 收起规格弹层、重拉菜单重新选 |
| `CART_409_02` | 窗口已停业 | 页面切到「休息中」态，换窗口 |
| `CART_409_03` | 菜品已下架 | 刷新菜单，让入口消失 |
| `CART_409_04` | 购物车种类已达上限 | 先删减再加，重试无用 |
| `CART_409_05` | 累加后数量超限 | 减少数量 |
| `CART_404_01` | 该行已被并发删除 | 重拉购物车 |
| `COMMENT_409_01` | 已评价过 | 收起提交入口，改为查看 |
| `COMMENT_409_02` | 订单未完成 | 收起入口，完成后再来 |
| `COMMENT_409_03` | 评论已不可回复 | 收起回复框 |
| `COMMENT_409_04` | 内容已被改动 | 重载楼层，别原地重试 |
| `COMMENT_404_01` | 评价已删除 | 退回列表 |

**四个必须记住的判断**

1. **注册冲突不拆码 = 白提示。** 原实现用 `username OR email` 一次查重，命中就返回「昵称或邮箱已存在」。
   注册页有两个输入框，学生看完不知道改哪一栏，前端也没法把错误落到具体字段。
   改为分别查重（顺带删掉那个合并查询，防止后人再用），并发注册的唯一键冲突也重查一次还原到具体字段。

2. **auth-service 会把下游的 409 吞成 500。** `register()` 原来只认 `BAD_REQUEST` 分支，其余非成功码走到
   `data == null → INTERNAL_ERROR`。用户服务改用 409 后，学生端只会看到「服务异常」。本次改为：基础设施故障仍按 503，
   其余业务码用 `RemoteErrorCode` 原样透传（新加 `RemoteErrorCode.statusOf(code, default)` 从码值取状态）。

3. **购物车三种「不可售」共用一句文案。** 「窗口、菜品或所选规格不存在、已停用或不可售」把窗口停业、
   菜品下架、规格失效糊成一句，而三者动作完全不同（换窗口 / 换菜 / 重选规格）。加购是学生每天做得最多的写操作，值得拆。

4. **细化码之后，前端按状态码分支的地方会「说错话」。** 领券页原来把所有 409 都当成「你已领取过这张券」并跳到可使用标签；
   码拆分后，「已领完」也会走这条分支，把学生引到一张并不存在的券上。本次改为按 `COUPON_409_01/02/08` 分流。

**修改文件**

| 文件 | 改动 |
|---|---|
| `user-api/.../UserErrorCode.java` | +2 码，序号从 10 起与支付凭据类分段 |
| `user-service/.../UserServiceImpl.java` | 注册改分别查重；新增 `registrationConflict()` 还原唯一键冲突字段 |
| `user-service/.../UserMapper.java` | 删除合并查重 `selectByUsernameOrEmail`（已无调用方，留着会被再次误用） |
| `auth-service/.../AuthServiceImpl.java` | 注册失败按「基础设施 503 / 业务码透传」两分 |
| `common-core/.../RemoteErrorCode.java` | 新增 `statusOf(code, default)`；放开「只能由解码器构造」的限制 |
| `cart-service/.../error/CartErrorCode.java` | 新增，6 码 |
| `cart-service/.../CartServiceImpl.java` | 加购时窗口停业与菜品下架分开抛 |
| `cart-service/.../CartRedisRepository.java` | 行不存在/种类上限/数量上限改用业务码 |
| `comment-api/.../error/CommentErrorCode.java` | 新增，5 码；`comment-api/pom.xml` 补 `common-response` 依赖 |
| `comment-service`（6 个实现类） | `OrderReviewServiceImpl`、`PurchaseVerifierImpl`、`CommentServiceImpl`、`WindowReviewServiceImpl`、`ReviewDiscussionServiceImpl`、`CommentMetadataWriterImpl` 改用业务码 |
| `common/http`（学生端） | `api/cart.uts` 的 `CartActionResult` 增加 `code`；`store/auth.uts` 的 `RegistrationResult` 增加 `code` |
| `pages/menu/menu.uvue` | 新增 `handleCartFailure`，8 处写操作失败统一按码分流 |
| `pages/register/register.uvue` | 昵称冲突高亮昵称框；邮箱冲突落到邮箱下方（本页邮箱锁定，动作由「重新验证邮箱」承担） |
| `pages/order/confirm.uvue` | 下单失败按 `STOCK_409_01` 提示改数量；券类码清空所选券并重开选择器 |
| `pages/coupons/list.uvue` | 领券失败改按 `COUPON_409_01/02/08` 分流，不再把所有 409 说成「已领取」 |
| `pages/review/create.uvue` | 已评价/未完成/内容变更把原因留在页面上，配合 `ready=false` 收起提交入口 |
| `pages/review/discussions.uvue` | 不可回复时收起回复对象并重载；版本冲突直接重载楼层 |

**刻意不做的**

| 对象 | 理由 |
|---|---|
| 工单「反馈已关闭，无法补充说明」 | `support/detail.uvue` 已按 `status != 'CLOSED'` 隐藏输入框，冲突只出现在过期页面上，现有文案已能解释 |
| 图片上传的类型/大小/数量 | 前端在选图时就能拦，编码只是把同一句话换个来源 |
| 支付密码剩余次数 | `PayPasswordServiceImpl` 的文案已带剩余次数，页面不需要分支 |
| 后台管理侧（审计、统计、推荐等 12 个服务） | 用户是员工而非学生，按 §3 的判据（曝光量 + 可自助处置）排在本批之后 |

**验证**

| 项 | 结果 |
|---|---|
| 离线编译 common-core / user-api / comment-api / cart-service / comment-service / user-service / auth-service | ✅ 全通过（user-api 31 / comment-api 3 / cart-service 24 / comment-service 76 / user-service 127 / auth-service 30 个源文件） |
| `CartErrorCodeConventionTest`（含 401 禁用约束） | ✅ 3/3 |
| `CartServiceImplTest`（新增「规格失效独立成码」用例） | ✅ 15/15 |
| `CommentErrorCodeConventionTest`（含 401 禁用约束） | ✅ 3/3 |
| `CommentServiceTest` / `WindowReviewServiceTest` / `PurchaseVerifierTest` / `OrderReviewServiceTest` | ✅ 10 + 4 + 2 + 3 |
| `UserErrorCodeConventionTest` | ✅ 3/3 |
| `UserAccountLoginTest`（新增「两个冲突分别成码」「唯一键冲突还原字段」） | ✅ 5/5 |
| `AuthServiceImplTest`（新增「保留下游码与状态」「基础设施故障仍 503」） | ✅ 17/17 |
| 学生端 `.uvue` / `.uts` | ⚠️ 无法命令行编译（HBuilderX 托管），需人工确认 |

**顺带修掉的回归**

`EmailOwnershipServiceTest` 与 `PasswordRecoveryServiceTest` 在这两轮之前**编译不过**：
两个实现类的构造器早已删掉 `ObjectMapper` 参数，测试仍在传第四个参数。它们让整个 auth-service 测试源码无法编译，
连带 `AuthServiceImplTest` 也跑不起来——和上一批 `PaymentServiceImplTest` 是同一类问题。已同步构造调用并移除无用 import。

### 10.8 跨服务调用的降级链路体检（2026-12-01 追加）

错误码只在「业务失败」这一层成立；如果下游根本连不上，请求还没进入业务逻辑，就走不到任何业务码。
本批单独体检降级链路，结论是**机制存在但四处断点，实际只有 order / cart / auth 三个服务真正具备降级能力**。

**四个断点**

| 断点 | 体检结果 | 后果 |
|---|---|---|
| 没有全局兜底 | `FeignException` 落到 `GlobalExceptionHandler.handleException(Exception)` | 下游超时被报成 `COMMON_500`「系统内部异常」，与「本服务代码写错了」无法区分 |
| 缺依赖 | `comment` / `coupon` / `user` / `notification` / `statistics` / `recommendation` 六个服务有 `@FeignClient(... fallbackFactory=)`，但 pom 里没有 `spring-cloud-starter-alibaba-sentinel` | Sentinel 不接管 Feign，降级工厂一次都不执行 |
| 开关未开 | `coupon` / `product` / `user` / `notification` / `statistics` 注入了带工厂的客户端却无 `feign.sentinel.enabled` | 与上一条同样：死代码 |
| 无 Feign 超时 | `auth` / `coupon` / `user` / `product` 四个服务没有任何 `spring.cloud.openfeign` 超时配置（`application.yml` 里那句 `connect-timeout: 2s` 是 Redis 的） | 走框架默认 10s 连接 + 60s 读超时，下游挂掉时请求线程被占用近一分钟，「快速失败」无从谈起 |

**改动**

| 文件 | 改动 |
|---|---|
| `common-web/.../handler/RemoteCallExceptionHandler.java` | 新增。`FeignException` → 5xx 与传输失败映射 `COMMON_503`「依赖服务暂时不可用」；4xx 保留 401/403/404/409/429/400 原语义 |
| 同上的 `@ConditionalOnClass(name = "feign.FeignException")` | `common-web` 以 `provided` 引入 openfeign，审计、文件这类不发远程调用的服务运行期没有 Feign 类，必须整体跳过注册，否则启动即崩 |
| 六个服务 `pom.xml` | 补 `spring-cloud-starter-alibaba-sentinel`（版本由 `spring-cloud-alibaba-dependencies` 管理） |
| 七个服务 `application.yml` | 补 `feign.sentinel.enabled: true` |
| `auth` / `coupon` / `user` / `product` 的 `application.yml` | 补 `spring.cloud.openfeign.client.config.default`：`connectTimeout 2000` / `readTimeout 3000`，与 order-service 全局默认一致 |

**为什么没有给其余二十多个客户端逐个写降级工厂**

判据只有一条：**降级工厂的价值 = 调用方拿到兜底响应后能不能继续办事**。逐个核对调用点后，
大部分已经在做容错，加工厂只是把「异常」换成内容完全相同的「503 响应」，行为零差异：

| 调用点 | 已有容错 |
|---|---|
| `AuthorAvatarServiceImpl#resolve` | 按 50 个分片 `try/catch (RuntimeException)`，失败只丢这一批头像 |
| `RecommendationQueryServiceImpl` | 商品复核与库存两处 `catch (RuntimeException) → FALLBACK` |
| `StatisticsScopeResolver` | `!SUCCESS` 或 `data == null` 时返回 `List.of()` |
| `PaymentServiceImpl` | 扣余额、读订单均先判 `SUCCESS_CODE` |

真正缺的是「既没 catch 也没判 code」的裸调用——这类现在由 `RemoteCallExceptionHandler` 统一接住，
结果同样是 503，因此不需要为每个客户端复制一份匿名实现。

**没做的：熔断规则本身**

Sentinel 现在能接管 Feign，但全仓**没有一条 `DegradeRule` / `FlowRule`**，也就是说只有「异常出口」，
没有「错误率升高后自动断开」。没有在代码里写死规则，原因有两条：

1. 资源名是 `ClientName#method(paramTypes)`，按方法精确匹配，接口改名或加参数后规则会**静默失效**，比不配更危险；
2. 阈值取决于真实容量，只能靠运行数据定，写死在仓库里只是猜。

建议在 Dashboard 或 Nacos 数据源配置，初始值：慢调用 `RT > 2000ms`、比例阈值 `50%`、最小请求数 `10`、熔断时长 `10s`。
`order-service` 与 `product-service` 的 pom 已引入 `sentinel-datasource-nacos`，补 `spring.cloud.sentinel.datasource` 即可持久化。

**验证**

| 项 | 结果 |
|---|---|
| 离线编译 `common-web` | ✅ 18 个源文件通过 |
| `RemoteCallExceptionHandlerTest` | ✅ 4/4：503 映射、`status=-1`（连接超时）、404 保语义、401 保语义 |
| pom 依赖改动 | ⚠️ 需 Maven 解析依赖树，离线 javac 无法验证；需在 `mvn -o dependency:tree` 或启动时确认 |
| 熔断规则 | ⚠️ 未配置，见上 |
