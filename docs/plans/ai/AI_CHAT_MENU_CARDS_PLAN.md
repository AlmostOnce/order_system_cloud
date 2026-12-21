# AI 对话回答下方渲染菜品卡片：方案

更新时间：2026-12-21
状态：源码与测试用例已实现，待运行验收
范围：`ai-service` 的对话响应契约与工具结果收集、学生端 `order_system_cloud_user` 的 AI 助手页面；不改 `search-service`、不新增数据库表、不新增对外接口
关联：[SPRING_AI_INTEGRATION.md](../../features/ai/SPRING_AI_INTEGRATION.md)、[AI_PENDING_DECISIONS.md](../../features/ai/AI_PENDING_DECISIONS.md)、[SEARCH_SERVICE.md](../../services/search/SEARCH_SERVICE.md)、[ADR-0001-milvus-vector-store.md](../../architecture/decisions/ADR-0001-milvus-vector-store.md)

## 1. 需求

学生在 AI 助手页问「推荐点清淡不辣的菜」「二食堂有什么好吃的」时，除了模型生成的文字回答，还要在回答气泡下方渲染对应菜品卡片：

- 卡片展示菜品图片、名称、价格、档口、餐厅；
- 点击卡片进入该档口菜单页，并定位到该菜品；
- 不新增对话接口、不改变现有文字回答的生成方式。

交互已确认：**点击进入档口菜单**，不在卡片上直接加购。

## 2. 现状与问题

### 2.1 真实链路

| 环节 | 位置 | 现状 |
| --- | --- | --- |
| 学生端发起对话 | `order_system_cloud_user/api/ai-assistant.uts:34-86` | `POST /ai/chat/stream`，只解析 `delta.text` 与 `done.answer/conversationId/invocationId` |
| 对话编排 | `ai-service/.../service/impl/AiChatServiceImpl.java:222-378` | 装配工具 → 调网关 → 写会话/审计 → 构造 `AiChatResponse` |
| 工具装配 | `ai-service/.../service/impl/AiReadOnlyToolProvider.java:98-108` | 每轮请求新建 `AiReadOnlyTools`，`ToolCallbacks.from` 生成回调 |
| 菜品检索工具 | `ai-service/.../service/impl/AiReadOnlyTools.java:188-223` | 调 `AiVectorMenuService.searchMenu`，拿到 `List<AiVectorSearchHit>` |
| 返回给模型 | 同上 | 只挑 `productId/productName/windowName/restaurantName/price/description/score` 拼 JSON 字符串 |
| SSE 结束事件 | `ai-service/.../service/impl/AiChatEndpointServiceImpl.java:61` | `done` 事件的 data 是完整 `AiChatResponse`，目前只有文本与调用元数据 |
| 学生端渲染 | `order_system_cloud_user/pages/assistant/chat.uvue:38-83` | 消息模型只有 `text/fromUser/invocationId/rating`，只渲染文本气泡 |

### 2.2 关键事实

- 结构化菜品数据在工具执行时**已经拿到**：`AiVectorSearchHit` 含 `productId`、`windowId`、`restaurantId`、`windowName`、`restaurantName`、`price`、`imageUrl`、`description`（`ai-service/.../dto/AiVectorSearchHit.java:36-53`）。
- 现有链路把它序列化成给模型看的字符串后就丢掉了，模型输出的正文是自然语言，前端无法可靠还原菜品。
- `done` 事件已承载整个 `AiChatResponse`，增加字段不需要新增 SSE 事件类型，前端 `parseJsonObject` 可直接解析。
- 学生端菜单页已支持 `windowId` + `productId` 参数定位（`order_system_cloud_user/pages/menu/menu.uvue:1550-1558`），搜索页已有同样的跳转写法（`order_system_cloud_user/pages/search/search.uvue:573`）。
- 学生端已有 `business-image` 组件处理菜品图片与加载失败兜底（`order_system_cloud_user/components/business-image/business-image.uvue:8`）。

## 3. 目标与非目标

目标：

1. 对话调用 `searchMenu` 工具时，把该工具的真实命中作为结构化卡片随回答返回。
2. 卡片在文字回答下方渲染，点击进入对应档口菜单并定位菜品。
3. 卡片数据只来自工具真实结果，**不让模型生成卡片 JSON**。
4. 卡片失败、回查失败、数据过期都不影响文字回答的生成与展示。

非目标：

- 不做卡片上直接加购、不做卡片内规格选择。
- 不为订单、购物车、优惠券等其它工具生成富卡片。
- 不把卡片数据落库（不入 `notification_db` 展示消息，不改会话记忆）。
- 不改 `search-service` 的 ES 搜索、不改 `AiVectorMenuService` 的检索契约。
- 不新增对外 HTTP 接口。
- 不在模型生成过程中流式推送卡片，卡片随 `done` 一次性返回。

## 4. 方案总览

核心思路：**工具结果旁路收集**。

```
用户提问
  → AiChatServiceImpl 创建本轮 AiReplyCards 收集器
  → 工具装配器把收集器注入 AiReadOnlyTools
  → 模型调用 searchMenu
      ├─ 向量检索返回候选
      ├─ 原有：裁剪后 JSON 字符串 → 模型（不变）
      └─ 新增：完整展示字段 → 收集器（去重、上限 5 条）
  → 模型生成文字回答（不变）
  → 构造响应前：回查商品实时数据，过滤失效卡片
  → AiChatResponse.cards + answer 一起返回
  → done 事件到达，前端把卡片挂到该条回答下渲染
```

选择理由：

- **不解析模型输出**：模型可能编造 `productId`、漏字段、改写价格；卡片必须与真实可售商品一致。
- **不二次检索**：回答生成后不再调 embedding，避免重复计费与结果漂移。
- **不改 SSE 协议**：`done` 事件本来就是完整响应对象，追加字段向后兼容。
- **不阻塞文字流**：`delta` 与原来一致，卡片在 `done` 才出现，正好位于回答下方。

## 5. 契约定义

### 5.1 响应字段

`AiChatResponse` 追加一个字段（record 组件名即 JSON 字段名）：

```
{
  "scene": "assistant",
  "conversationId": "…",
  "answer": "推荐这几个清淡的菜……",
  "provider": "ollama",
  "model": "…",
  "promptVersion": 3,
  "inputTokens": 0,
  "outputTokens": 0,
  "totalTokens": 0,
  "durationMs": 1234,
  "invocationId": 1001,
  "cards": [
    {
      "productId": 123,
      "windowId": 45,
      "restaurantId": 6,
      "productName": "清炒时蔬",
      "windowName": "二食堂 3 号窗口",
      "restaurantName": "二食堂",
      "price": 8.50,
      "imageUrl": "https://…/product/…",
      "description": "少油少盐，当季蔬菜"
    }
  ]
}
```

字段约束：

| 字段 | 类型 | 规则 |
| --- | --- | --- |
| `cards` | 数组 | 没有命中或无工具调用时为空数组，不返回 `null`；最多 5 条 |
| `productId` / `windowId` | 正整数 | 任一缺失或非正的候选不进入卡片 |
| `restaurantId` | 正整数 | 用于展示与后续范围校验，可空时按卡片不展示餐厅处理 |
| `productName` / `windowName` / `restaurantName` | 字符串 | 以实时回查结果为准，回查不可用时为空字符串 |
| `price` | 十进制数 | 以实时回查结果为准；前端固定两位小数展示 |
| `imageUrl` | 字符串 | 可为空，前端走 `business-image` 的兜底图 |
| `description` | 字符串 | 截断到 80 个字符，与给模型的裁剪口径一致 |

`/ai/chat` 与 `/ai/chat/stream` 的 `done` 事件共用同一个 `AiChatResponse`，两个入口同时生效。

### 5.2 与给模型的 JSON 的关系

给模型的工具结果保持现有结构不变（`items[].productId/productName/windowName/restaurantName/price/description/score`），卡片是同一批命中的另一份投影。两份数据来自同一次检索，不重复调用下游。

## 6. 后端改造

### 6.1 新增 `AiMenuCard`

`ai-service/src/main/java/com/hbue/ordering/ai/dto/AiMenuCard.java`

```java
/**
 * 对话回答附带的菜品卡片。
 *
 * <p>字段来自 searchMenu 工具的真实检索命中，经商品服务实时回查后填充；
 * 只承载展示与页面跳转所需信息，不承载库存、规格与下单参数。</p>
 *
 * @param productId      菜品 ID，与档口 ID 一起构成跳转定位
 * @param windowId       档口 ID
 * @param restaurantId   餐厅 ID，可能为空
 * @param productName    菜品名称
 * @param windowName     档口名称
 * @param restaurantName 餐厅名称
 * @param price          当前价格，用于展示，不作为下单依据
 * @param imageUrl       菜品图片地址，可能为空
 * @param description    菜品简介，截断到 80 个字符
 */
public record AiMenuCard(
        Long productId,
        Long windowId,
        Long restaurantId,
        String productName,
        String windowName,
        String restaurantName,
        BigDecimal price,
        String imageUrl,
        String description
) {
}
```

### 6.2 新增本轮收集器 `AiReplyCards`

`ai-service/src/main/java/com/hbue/ordering/ai/support/AiReplyCards.java`

放在 `support` 而不是 `dto`：它不是对外传输契约，而是有状态的请求级支撑对象；按项目结构约定，非服务类与值对象都不放进 `service` / `service/impl`。

职责：一次对话请求内收集卡片，去重、限流、产出不可变快照。

```java
/**
 * 单轮对话的菜品卡片收集器。
 *
 * <p>每个对话请求新建一个实例，只在该请求的工具执行线程内写入，不做跨请求共享，
 * 因此不需要加锁。重复的 windowId + productId 只保留第一条命中，总数上限 5 条，
 * 与 searchMenu 工具的 topK 上限一致，避免模型多次调工具时卡片无限增长。</p>
 */
public final class AiReplyCards {

    /** 单轮回答最多展示的卡片数，与 MENU_MAX_TOP_K 对齐。 */
    private static final int MAX_CARDS = 5;

    /** 按命中顺序保存卡片，保证展示顺序与相似度排序一致。 */
    private final List<AiMenuCard> cards = new ArrayList<>(MAX_CARDS);

    /** 去重键，避免同一菜品在多次工具调用中重复出现。 */
    private final Set<String> seen = new HashSet<>();

    /**
     * 追加一张卡片；已满、重复或定位字段缺失时静默忽略。
     *
     * @param card 候选卡片
     */
    public void add(AiMenuCard card) {
        if (card == null || cards.size() >= MAX_CARDS) return;
        if (card.productId() == null || card.productId() <= 0
                || card.windowId() == null || card.windowId() <= 0) return;
        if (!seen.add(card.windowId() + ":" + card.productId())) return;
        cards.add(card);
    }

    /**
     * 返回当前卡片的不可变快照；调用方不能通过返回值修改收集器状态。
     *
     * @return 不可变卡片列表
     */
    public List<AiMenuCard> snapshot() {
        return List.copyOf(cards);
    }

    /** 是否收集到卡片。 */
    public boolean isEmpty() {
        return cards.isEmpty();
    }
}
```

### 6.3 工具记录卡片

`ai-service/.../service/impl/AiReadOnlyTools.java`

改动点：

1. 构造器追加 `AiReplyCards replyCards` 参数，保存为字段；
2. `searchMenu` 在组装给模型 `items` 的同一循环里，把命中投影成卡片写入收集器；
3. `toCard` 只做字段映射与描述截断，不做回查——回查放在对话编排层，避免拖慢工具执行与模型下一跳。

```java
@Tool(name = "searchMenu", description = "…")
public String searchMenu(
        @ToolParam(description = "菜品描述或关键词…", required = false) Object query,
        @ToolParam(description = "返回条数…", required = false) Object topK) {
    return run("searchMenu", digest("query", query, "topK", topK), () -> {
        String normalizedQuery = truncateByCodePoints(asText(query).trim(), MENU_QUERY_MAX_CHARS);
        if (normalizedQuery.isEmpty()) throw new ToolParameterException("query 不能为空");
        int requestedTopK = clamp(asInt(topK), MENU_DEFAULT_TOP_K, 1, MENU_MAX_TOP_K);
        AiVectorSearchRequest request = new AiVectorSearchRequest();
        request.setQuery(normalizedQuery);
        request.setTopK(requestedTopK);
        AiVectorSearchResponse response = vectorMenuService.searchMenu(request);
        List<Map<String, Object>> items = new ArrayList<>();
        for (AiVectorSearchHit hit : safe(response == null ? null : response.hits())) {
            if (items.size() >= requestedTopK) break;
            // 给模型的裁剪视图：字段与顺序保持不变。
            items.add(map(
                    "productId", hit.productId(),
                    "productName", hit.productName(),
                    "windowName", hit.windowName(),
                    "restaurantName", hit.restaurantName(),
                    "price", hit.price(),
                    "description", truncateByCodePoints(hit.description(), 80),
                    "score", hit.score() == null ? null : round4(hit.score())));
            // 给前端的展示卡片：同一批命中的另一份投影，收集器内部做去重与上限。
            replyCards.add(toCard(hit));
        }
        Map<String, Object> result = map("items", items);
        if (items.isEmpty()) result.put("message", "未检索到匹配菜品");
        return JSON.writeValueAsString(result);
    });
}

/**
 * 把向量命中投影成展示卡片；描述与给模型的口径一致，避免两处截断规则漂移。
 *
 * @param hit 向量命中
 * @return 卡片候选，定位字段缺失时返回 null，由收集器丢弃
 */
private AiMenuCard toCard(AiVectorSearchHit hit) {
    if (hit == null) return null;
    return new AiMenuCard(hit.productId(), hit.windowId(), hit.restaurantId(),
            hit.productName(), hit.windowName(), hit.restaurantName(),
            hit.price(), hit.imageUrl(), truncateByCodePoints(hit.description(), 80));
}
```

写入位置必须放在 `run` 的 supplier 内：下游失败时 `run` 会吞掉异常并返回错误 JSON，此时不应产生卡片。

### 6.4 工具装配器返回绑定

`ai-service/.../service/AiToolProvider.java`

该接口需要新增对 `com.hbue.ordering.ai.support.AiReplyCards` 的引用。

```java
/**
 * 一轮对话的工具装配结果。
 *
 * @param callbacks 交给模型调用的工具回调，非空
 * @param cards     本轮工具执行过程中收集的展示卡片，随回答返回
 */
record ToolBinding(List<ToolCallback> callbacks, AiReplyCards cards) {
    ToolBinding {
        callbacks = callbacks == null ? List.of() : List.copyOf(callbacks);
        cards = cards == null ? new AiReplyCards() : cards;
    }
}

/**
 * 构造当前请求可用的只读工具回调与卡片收集器。
 *
 * @return 工具绑定，callbacks 非空
 */
ToolBinding toolBinding(long userId, String sceneCode, String authorization);

/**
 * 便利方法：只需要工具回调的调用方使用；内部委托给 toolBinding。
 */
default List<ToolCallback> toolCallbacks(long userId, String sceneCode, String authorization) {
    return toolBinding(userId, sceneCode, authorization).callbacks();
}
```

`ai-service/.../service/impl/AiReadOnlyToolProvider.java`

```java
@Override
public ToolBinding toolBinding(long userId, String sceneCode, String authorization) {
    // 工具关闭或缺少可信令牌时不提供工具，也不产生卡片。
    if (!properties.getTools().isEnabled() || authorization == null || authorization.isBlank()) {
        return new ToolBinding(List.of(), new AiReplyCards());
    }
    AiReplyCards cards = new AiReplyCards();
    AiReadOnlyTools tools = new AiReadOnlyTools(
            userId, sceneCode, authorization,
            orderReadClient, cartReadClient, couponReadClient, productReadClient,
            vectorMenuService, toolCallLogService, cards);
    return new ToolBinding(List.of(ToolCallbacks.from(tools)), cards);
}
```

`toolCallbacks` 保留为接口默认方法后，现有 `AiReadOnlyToolsTest` 中三处 `provider.toolCallbacks(...)` 断言无需改动；仅 `new AiReadOnlyTools(...)` 的构造调用需要补一个收集器参数。

### 6.5 对话编排透传卡片

`ai-service/.../service/impl/AiChatServiceImpl.java`

1. `resolveToolCallbacks`（当前 392-398 行）改为返回 `AiToolProvider.ToolBinding`（方法名保留，避免调用点无谓改动）；
2. `execute` 中 `toolCallbacks` 变量从绑定获取，同时保留 `cards` 引用；
3. 在构造 `AiChatResponse`（当前 366-368 行）前调用回查器，把结果作为新字段传入。

```java
// 4.1 装配本轮只读工具与卡片收集器：没有可信令牌时两者都为空。
AiToolProvider.ToolBinding binding = resolveToolCallbacks(userId, scene.getCode(), authorization);
List<ToolCallback> toolCallbacks = binding.callbacks();
String systemPrompt = ...;

// …模型调用、结算、会话回写、outbox 均保持原样…

// 11.1 构造响应前回查卡片：只影响卡片，不影响已回答成功的文字与审计。
List<AiMenuCard> cards = cardResolver.resolve(binding.cards().snapshot());

return new AiChatResponse(
        scene.getCode(), conversationId, answer, provider, responseModel, prompt.version(),
        usage.inputTokens(), usage.outputTokens(), usage.totalTokens(), durationMs, invocationId, cards);
```

顺序要求：回查放在配额结算、会话回写、审计写入之后。这样即使回查抛错，也能先把成功的调用记完；实现上回查器内部吞掉所有异常，不向外抛。

### 6.6 新增回查器 `AiMenuCardResolver` / `AiMenuCardResolverImpl`

按服务层约定拆成接口与实现，接口放 `service`、实现放 `service/impl` 并命名为 `*Impl`：

`ai-service/src/main/java/com/hbue/ordering/ai/service/AiMenuCardResolver.java`

```java
/**
 * 菜品卡片实时回查器。
 *
 * <p>向量文档里的名称、价格、可售状态是同步周期内的快照，可能滞后。卡片是用户会点击的
 * 导航入口，因此逐条用商品服务的单菜品内部接口回查，用实时数据覆盖卡片字段。</p>
 */
public interface AiMenuCardResolver {

    /**
     * 回查并覆盖卡片字段。
     *
     * @param candidates 工具收集到的卡片候选，可为空
     * @return 通过回查的卡片；全部失败时为空列表
     */
    List<AiMenuCard> resolve(List<AiMenuCard> candidates);
}
```

`ai-service/src/main/java/com/hbue/ordering/ai/service/impl/AiMenuCardResolverImpl.java`

```java
/**
 * 菜品卡片实时回查实现。
 *
 * <p>商品服务单菜品接口返回空列表表示已不可售，直接丢弃该卡片；定位信息与候选不一致
 * 时同样丢弃；调用异常按「无法证明可售」处理，只丢这张卡片。任何失败都不向外抛出，
 * 不能因为卡片影响已经生成的回答。逐条回查最多 5 次内网调用，不做并行，避免为一个小
 * 功能引入额外线程池与超时管理成本。</p>
 */
@Service
public class AiMenuCardResolverImpl implements AiMenuCardResolver {

    private final ProductSearchSourceClient productSource;
    private final String internalToken;

    public AiMenuCardResolverImpl(ProductSearchSourceClient productSource,
                                  @Value("${internal.scope.token:}") String internalToken) {
        this.productSource = productSource;
        this.internalToken = internalToken;
    }

    @Override
    public List<AiMenuCard> resolve(List<AiMenuCard> candidates) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        List<AiMenuCard> result = new ArrayList<>(candidates.size());
        for (AiMenuCard candidate : candidates) {
            try {
                ApiResponse<List<ProductSearchDocument>> response =
                        productSource.loadProductDocument(internalToken, candidate.windowId(), candidate.productId());
                if (response == null || !"COMMON_000".equals(response.getCode())
                        || response.getData() == null || response.getData().isEmpty()) continue;
                if (response.getData().size() != 1) continue;
                ProductSearchDocument product = response.getData().getFirst();
                if (!Objects.equals(product.productId(), candidate.productId())
                        || !Objects.equals(product.windowId(), candidate.windowId())) continue;
                result.add(new AiMenuCard(product.productId(), product.windowId(), product.restaurantId(),
                        product.productName(), product.windowName(), product.restaurantName(),
                        product.price(), product.imageUrl(), candidate.description()));
            } catch (RuntimeException ignored) {
                // 回查失败只丢卡片，回答已经生成，不能因此报错或回滚任何已写入的审计。
            }
        }
        return List.copyOf(result);
    }
}
```

说明：

- `loadProductDocument` 在菜品不可售、窗口或餐厅停用时返回空列表（见 [SEARCH_SERVICE.md](../../services/search/SEARCH_SERVICE.md)）；这正是需要的可售判据。
- `description` 沿用候选中的截断值，实时快照的完整描述可能超过卡片展示长度。
- 内部令牌缺失时调用会失败，表现为卡片全部被丢弃；与现有 `search-service` 语义搜索对内部令牌的处理一致，不新增默认值。

### 6.7 响应 DTO

`ai-service/.../dto/AiChatResponse.java` 追加组件：

```java
/**
 * 回答附带的菜品卡片；未调用菜品检索工具时为空数组。
 */
List<AiMenuCard> cards
```

record 新增组件会变更全部构造调用点，当前只有 `AiChatServiceImpl` 一处生产调用，测试中若有构造需同步补 `List.of()`。

## 7. 前端改造（`order_system_cloud_user`）

### 7.1 解析

`api/ai-assistant.uts`

```uts
/** 回答附带的菜品卡片，字段与后端 AiMenuCard 对齐。 */
export type AssistantMenuCard = {
    productId: number,
    windowId: number,
    productName: string,
    windowName: string,
    price: number,
    imageUrl: string
}

export type AssistantAnswer = {
    answer: string,
    conversationId: string,
    invocationId: number,
    cards: Array<AssistantMenuCard>
}

/**
 * 解析 done 事件里的卡片数组；字段缺失的条目跳过，不影响文字回答。
 */
function parseCards(payload: UTSJSONObject): Array<AssistantMenuCard> {
    const list = jsonArray(payload, 'cards')
    const result: Array<AssistantMenuCard> = []
    if (list == null) return result
    for (let i = 0; i < list.length; i++) {
        const item = list[i] as UTSJSONObject
        const productId = jsonNumber(item, 'productId') ?? 0
        const windowId = jsonNumber(item, 'windowId') ?? 0
        const productName = jsonString(item, 'productName') ?? ''
        if (productId <= 0 || windowId <= 0 || productName.length == 0) continue
        result.push({
            productId: productId,
            windowId: windowId,
            productName: productName,
            windowName: jsonString(item, 'windowName') ?? '',
            price: jsonNumber(item, 'price') ?? 0,
            imageUrl: jsonString(item, 'imageUrl') ?? ''
        })
    }
    return result
}
```

`parseAssistantAnswer` 与 `streamAssistant` 的 `done` 分支都补上 `cards: parseCards(payload)`；没有该字段时解析结果为空数组，兼容旧后端。

### 7.2 渲染

`pages/assistant/chat.uvue`

```uts
type Message = {
    id: number,
    text: string,
    fromUser: boolean,
    invocationId: number,
    rating: number,
    cards: Array<AssistantMenuCard>
}

/** 卡片点击进入档口菜单并定位菜品，与搜索页跳转保持一致。 */
function openCard(card: AssistantMenuCard): void {
    uni.navigateTo({ url: '/pages/menu/menu?windowId=' + card.windowId + '&productId=' + card.productId })
}
```

模板在文字气泡之后、评分按钮之前插入卡片列表：

```html
<view v-if="!item.fromUser && item.cards.length > 0" class="assistant-cards">
    <view v-for="card in item.cards" :key="card.windowId + ':' + card.productId"
        class="assistant-card" @click="openCard(card)">
        <business-image class="assistant-card-image" :src="card.imageUrl" kind="product" :preview="false"></business-image>
        <view class="assistant-card-body">
            <text class="assistant-card-name">{{ card.productName }}</text>
            <text class="assistant-card-window">{{ card.windowName }}</text>
            <text class="assistant-card-price">¥{{ formatPrice(card.price) }}</text>
        </view>
    </view>
</view>
```

样式约定：

- 卡片整体宽度不超过气泡最大宽度（`max-width: 88%`），纵向排列，间距 8px；
- 圆角 12px、白底、轻边框，与回答气泡同一视觉层级，不做浮夸阴影；
- 图片 56×56、圆角 8px；名称单行省略，价格用主题橙色；
- 只做按压反馈（`scale(0.98)` + 背景微调），不加循环动画；
- 卡片出现时沿用页面已有的 `scrollBottom()`，不额外做入场动画，避免流式追加文字时反复触发。

新增依赖：`import BusinessImage from '../../components/business-image/business-image.uvue'`。

价格格式化直接复用搜索页口径（`value.toFixed(2)`，见 `pages/search/search.uvue:273-275`），在助手页内定义一个同名局部函数即可，不抽公共工具。

## 8. 一致性与降级

| 场景 | 行为 |
| --- | --- |
| 模型未调用 `searchMenu` | `cards` 为空数组，页面不渲染卡片区 |
| 向量检索无命中 | 工具返回 `message`，`cards` 为空数组 |
| 模型重复调用 `searchMenu` | 收集器按 `windowId:productId` 去重，最多 5 条 |
| 商品已下架 / 窗口停用 | 回查返回空列表，该卡片被丢弃 |
| 商品服务超时或不可用 | 该卡片被丢弃，文字回答照常返回 |
| 向量快照价格过期 | 回查成功后用实时价格覆盖；回查失败则卡片不展示 |
| 模型回答为空或失败 | 走原有失败路径，不返回卡片 |
| 前端解析到未知/缺失字段 | 跳过该条卡片，文字回答不受影响 |

明确边界：卡片是导航入口，不是下单依据；真正下单时由菜单页与购物车重新校验可售状态与价格。

## 9. 安全与权限

- 不新增接口与权限点；`/ai/chat`、`/ai/chat/stream` 的认证与配额规则不变。
- 卡片字段只包含当前用户通过菜单检索可见的公开商品信息，不含他人订单、手机号等隐私。
- 工具仅在请求携带可信 `Authorization` 时装配，无令牌时既无工具调用也无卡片。
- 回查使用内部令牌调用商品内部接口，令牌不进入响应、不写日志。
- 卡片中的 `productId/windowId` 会拼进前端跳转 URL，但只作为页面参数，菜单页自身按身份与可售状态重新校验，不构成越权入口。

## 10. 性能与容量

| 项 | 影响 |
| --- | --- |
| 工具执行 | 除对象投影外无额外开销；不增加 embedding 或下游调用 |
| 回查 | 最多 5 次串行内网调用，正常在毫秒级；任一失败只丢卡片 |
| SSE 体积 | 每卡片约 200～400 字节，5 条约 1～2 KB，可忽略 |
| 内存 | 收集器随请求创建，请求结束即回收，不引入缓存 |
| 指标 | 不新增指标；避免以 `productId` 作为标签造成高基数 |

回查发生在文字回答完成之后、`done` 事件发送之前。若商品服务整体变慢，会推迟 `done` 到达时间，但不会中断已流式输出的正文；连接超时由现有 `SseEmitter` 130 秒上限兜底。

## 11. 兼容与回滚

- 响应只追加字段，旧版学生端会忽略 `cards`，行为与现在完全一致。
- 新版学生端对缺少 `cards` 的旧后端按空数组处理，可灰度发布任意一端。
- 不涉及数据库迁移、配置项与网关路由。
- 回滚只需还原 `ai-service` 与学生端代码；已产生的对话与审计数据不受影响。

## 12. 测试与验收

### 12.1 单元测试

| 用例 | 断言 |
| --- | --- |
| `AiReplyCardsTest.add` 重复菜品 | 只保留第一条 |
| `AiReplyCardsTest.add` 第 6 条 | 被忽略，`snapshot()` 长度为 5 |
| `AiReplyCardsTest.add` 缺失 `productId/windowId` | 被忽略 |
| `AiReadOnlyToolsTest.searchMenu` 成功 | 收集器拿到与 `items` 同源同序的卡片，描述截断 80 字 |
| `AiReadOnlyToolsTest.searchMenu` 下游失败 | 收集器为空 |
| `AiMenuCardResolverImplTest` 回查为空列表 | 卡片被丢弃 |
| `AiMenuCardResolverImplTest` 定位不一致 | 卡片被丢弃 |
| `AiMenuCardResolverImplTest` 调用抛异常 | 返回空列表且不抛错 |
| `AiChatServiceImpl` 成功路径 | `AiChatResponse.cards` 与收集器快照一致 |
| `AiChatServiceImpl` 无令牌 | `cards` 为空数组 |

### 12.2 手工验收

1. 学生端进入「点餐助手」，提问「推荐点清淡不辣的菜」。
2. 文字回答正常流式输出；结束后回答下方出现 ≤5 张卡片，含图片、名称、价格、档口。
3. 点击卡片进入对应档口菜单并定位到该菜品。
4. 提问「我还有哪些券」「我的订单」等不涉及菜品的消息，回答下方不出现卡片。
5. 停用商品服务后提问菜品推荐：文字回答是否仍正常（允许卡片缺失）。
6. 用已被下架的历史菜品构造向量数据后提问：该菜品不出现在卡片中。

## 13. 实施顺序与影响面

| 步骤 | 文件 | 类型 |
| --- | --- | --- |
| 1 | `ai-service/.../dto/AiMenuCard.java` | 新增 |
| 2 | `ai-service/.../support/AiReplyCards.java` | 新增 |
| 3 | `ai-service/.../service/impl/AiReadOnlyTools.java` | 构造器加参数；`searchMenu` 写入卡片 |
| 4 | `ai-service/.../service/AiToolProvider.java` | 新增 `ToolBinding` 与 `toolBinding`，保留 `toolCallbacks` 默认方法 |
| 5 | `ai-service/.../service/impl/AiReadOnlyToolProvider.java` | 实现 `toolBinding` |
| 6 | `ai-service/.../service/AiMenuCardResolver.java`、`.../service/impl/AiMenuCardResolverImpl.java` | 新增 |
| 7 | `ai-service/.../dto/AiChatResponse.java` | 追加 `cards` |
| 8 | `ai-service/.../service/impl/AiChatServiceImpl.java` | 取得绑定、回查、透传 |
| 9 | `ai-service/src/test/.../AiReadOnlyToolsTest.java` | 构造调用补参数 |
| 10 | `ai-service/src/test/...`（新增 `AiReplyCardsTest`、`AiMenuCardResolverImplTest`） | 新增 |
| 11 | 学生端 `api/ai-assistant.uts` | 类型与解析 |
| 12 | 学生端 `pages/assistant/chat.uvue` | 渲染、跳转、样式 |

后端构建与测试按项目约定由用户明确要求后再执行，本方案只涉及源码改动。

## 14. 未纳入范围

- 卡片加购、规格选择、库存展示。
- 订单、购物车、优惠券等工具的富卡片（若后续需要，把 `cards` 泛化为带 `type` 的 `attachments` 数组更稳妥）。
- 卡片顺序按销量/评分重排，当前严格沿用向量相似度顺序。
- 卡片数据落库与历史对话回放（当前展示消息只存文本）。
- 流式过程中提前推送卡片。

## 15. 待确认事项

| 事项 | 现状 | 建议 |
| --- | --- | --- |
| 卡片是否需要展示餐厅名 | 当前字段已预留 `restaurantName`，卡片模板暂不展示 | 档口名通常已含食堂信息，先不展示，避免卡片过高 |
| 下架菜品是否要给出提示 | 当前直接丢弃该卡片 | 保持静默丢弃，避免在回答下方增加解释性文案 |
| 卡片数量是否要跟随模型请求的 topK | 当前固定上限 5、实际数量等于工具命中数 | 保持现状，模型本来就把 `topK` 限制在 1～5 |
| 是否需要对卡片回查结果做短时缓存 | 当前不缓存 | 单轮最多 5 次内网调用，暂不引入缓存与失效逻辑 |
