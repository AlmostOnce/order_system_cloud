package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiCartReadClient;
import com.hbue.ordering.ai.client.AiCouponReadClient;
import com.hbue.ordering.ai.client.AiOrderReadClient;
import com.hbue.ordering.ai.client.AiProductReadClient;
import com.hbue.ordering.ai.client.dto.AiCartItemView;
import com.hbue.ordering.ai.client.dto.AiCartView;
import com.hbue.ordering.ai.client.dto.AiCartWindowView;
import com.hbue.ordering.ai.client.dto.AiOrderItemView;
import com.hbue.ordering.ai.client.dto.AiOrderPageView;
import com.hbue.ordering.ai.client.dto.AiOrderSummaryView;
import com.hbue.ordering.ai.client.dto.AiUserCouponView;
import com.hbue.ordering.ai.client.dto.AiWindowView;
import com.hbue.ordering.ai.dto.AiVectorSearchHit;
import com.hbue.ordering.ai.dto.AiMenuCard;
import com.hbue.ordering.ai.support.AiReplyCards;
import com.hbue.ordering.ai.dto.AiVectorSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorSearchResponse;
import com.hbue.ordering.ai.service.AiToolCallLogService;
import com.hbue.ordering.ai.service.AiVectorMenuService;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 助手可调用的业务只读工具集。
 *
 * <p><b>边界</b>：工具全部只读，不调用任何写接口；工具对象每次对话请求新建，持有
 * 当前用户编号、场景与原始 {@code Authorization} 头，下游服务按令牌身份返回数据。
 * 模型生成的参数一律视为不可信输入：只接受查询词、条数上限等非身份参数，所有 ID
 * 与数值在服务端夹取范围，不接受用户 ID、订单归属等敏感参数。</p>
 *
 * <p><b>返回约定</b>：返回给模型的是裁剪后的 JSON 字符串，只含回答所需字段并限制
 * 条数；下游失败或参数非法时不抛异常给模型调用链，而是返回带 {@code error} 的
 * JSON，让模型如实告知用户无法查询。每次执行无论成功失败都写一条工具调用审计，
 * 只记录工具名、参数摘要与耗时，不记录下游响应。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
public class AiReadOnlyTools {

    /**
     * 日志对象。只记录工具名、错误码与异常类型，不记录用户输入或下游响应正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiReadOnlyTools.class);

    /**
     * JSON 序列化器。工具返回值只包含字符串、数字、布尔、列表与映射，不需要注册额外模块。
     */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 统一成功响应码。
     */
    private static final String SUCCESS_CODE = "COMMON_000";

    /**
     * 菜单检索默认返回条数与上限。
     */
    private static final int MENU_DEFAULT_TOP_K = 3;
    private static final int MENU_MAX_TOP_K = 5;
    private static final int MENU_QUERY_MAX_CHARS = 50;

    /**
     * 最近订单默认返回条数与上限，以及单笔订单最多展示的商品行数。
     */
    private static final int ORDER_DEFAULT_LIMIT = 3;
    private static final int ORDER_MAX_LIMIT = 5;
    private static final int ORDER_ITEM_MAX_LINES = 5;

    /**
     * 购物车最多展示的条目总数。
     */
    private static final int CART_ITEM_MAX_LINES = 20;

    /**
     * 优惠券最多返回条数。
     */
    private static final int COUPON_MAX_ITEMS = 10;

    /**
     * 营业窗口最多返回条数与关键词长度上限。
     */
    private static final int WINDOW_MAX_ITEMS = 15;
    private static final int WINDOW_KEYWORD_MAX_CHARS = 30;

    /**
     * 手机号脱敏规则：与输入防护同口径，避免模型把手机号带入参数摘要。
     */
    private static final Pattern PHONE_PATTERN = Pattern.compile("(1\\d{2})\\d{4}(\\d{4})");

    /**
     * 当前用户编号，用于审计记录。
     */
    private final long userId;

    /**
     * 当前场景编码，用于审计记录。
     */
    private final String sceneCode;

    /**
     * 当前请求的 Authorization 头原文，透传给下游服务完成身份校验。
     */
    private final String authorization;

    /**
     * 订单只读客户端。
     */
    private final AiOrderReadClient orderReadClient;

    /**
     * 购物车只读客户端。
     */
    private final AiCartReadClient cartReadClient;

    /**
     * 优惠券只读客户端。
     */
    private final AiCouponReadClient couponReadClient;

    /**
     * 窗口只读客户端。
     */
    private final AiProductReadClient productReadClient;

    /**
     * 菜单向量检索服务。
     */
    private final AiVectorMenuService vectorMenuService;

    /** 规则与帮助文档的语义检索服务。 */
    private final AiKnowledgeSearchService knowledgeSearch;

    /**
     * 工具调用审计服务。
     */
    private final AiToolCallLogService toolCallLogService;

    /** 本轮成功检索的卡片候选，与给模型的结果来自同一次查询。 */
    private final AiReplyCards replyCards;

    /**
     * 创建只读工具集。
     *
     * @param userId             当前用户内部编号
     * @param sceneCode          AI 场景编码
     * @param authorization      当前请求的 Authorization 头原文
     * @param orderReadClient    订单只读客户端
     * @param cartReadClient     购物车只读客户端
     * @param couponReadClient   优惠券只读客户端
     * @param productReadClient  窗口只读客户端
     * @param vectorMenuService  菜单向量检索服务
     * @param knowledgeSearch    知识库检索服务
     * @param toolCallLogService 工具调用审计服务
     * @param replyCards         本轮卡片收集器
     */
    public AiReadOnlyTools(long userId, String sceneCode, String authorization,
                           AiOrderReadClient orderReadClient,
                           AiCartReadClient cartReadClient,
                           AiCouponReadClient couponReadClient,
                           AiProductReadClient productReadClient,
                           AiVectorMenuService vectorMenuService,
                           AiKnowledgeSearchService knowledgeSearch,
                           AiToolCallLogService toolCallLogService, AiReplyCards replyCards) {
        this.userId = userId;
        this.sceneCode = sceneCode;
        this.authorization = authorization;
        this.orderReadClient = orderReadClient;
        this.cartReadClient = cartReadClient;
        this.couponReadClient = couponReadClient;
        this.productReadClient = productReadClient;
        this.vectorMenuService = vectorMenuService;
        this.knowledgeSearch = knowledgeSearch;
        this.toolCallLogService = toolCallLogService;
        this.replyCards = replyCards;
    }

    /**
     * 检索规则、公告和帮助文档，返回片段及来源供回答引用。
     * @param query 用户的规则或帮助问题
     * @param category 可选分类编码
     * @return 带标题、章节、文件键和相似度的 JSON
     */
    @Tool(name = "searchKnowledgeBase", description = "查询食堂规则、公告、帮助中心和饮食知识。回答规则问题时引用返回的标题和章节，未命中时说明没有相关依据。")
    public String searchKnowledgeBase(
            @ToolParam(description = "需要查询的规则或帮助问题") String query,
            @ToolParam(description = "可选分类编码，如 rule、faq、guide、notice、nutrition", required = false) String category) {
        return run("searchKnowledgeBase", digest("query", query, "category", category), () -> {
            if (query == null || query.isBlank()) throw new ToolParameterException("query 不能为空");
            var hits = knowledgeSearch.search(truncateByCodePoints(query.strip(), 500), null, null, category);
            Map<String, Object> result = map("hits", hits);
            if (hits.isEmpty()) result.put("message", "未在知识库中找到相关依据，请勿猜测，如实告知并引导联系人工客服");
            return JSON.writeValueAsString(result);
        });
    }

    /**
     * 按自然语言检索在售菜品。
     *
     * @param query 用户想吃的菜品描述或关键词，最多 50 字；声明为 {@link Object} 以容忍
     *              小模型把字符串参数传成对象或数组，方法内统一收敛为文本
     * @param topK  返回条数，1~5，默认 3；同样容忍非数字类型
     * @return JSON 字符串，包含匹配菜品列表
     */
    @Tool(name = "searchMenu", description = "按自然语言描述检索校园食堂在售菜品，返回菜品名称、所属窗口与餐厅、价格与简介。用户询问推荐菜品、想吃什么、某窗口有什么菜时调用。")
    public String searchMenu(
            @ToolParam(description = "菜品描述或关键词，请直接传字符串，例如「清淡不辣的菜」「鸡腿饭」", required = false) Object query,
            @ToolParam(description = "返回条数，请直接传 1 到 5 的整数，默认 3", required = false) Object topK) {
        return run("searchMenu", digest("query", query, "topK", topK), () -> {
            String normalizedQuery = truncateByCodePoints(asText(query).trim(), MENU_QUERY_MAX_CHARS);
            if (normalizedQuery.isEmpty()) {
                throw new ToolParameterException("query 不能为空");
            }
            int requestedTopK = clamp(asInt(topK), MENU_DEFAULT_TOP_K, 1, MENU_MAX_TOP_K);
            AiVectorSearchRequest request = new AiVectorSearchRequest();
            request.setQuery(normalizedQuery);
            request.setTopK(requestedTopK);
            AiVectorSearchResponse response = vectorMenuService.searchMenu(request);
            List<Map<String, Object>> items = new ArrayList<>();
            for (AiVectorSearchHit hit : safe(response == null ? null : response.hits())) {
                // 检索服务通常已按 topK 截断，这里再限一次，防止替身或上游变更返回过多条目放大模型输入。
                if (items.size() >= requestedTopK) {
                    break;
                }
                items.add(map(
                        "productId", hit.productId(),
                        "productName", hit.productName(),
                        "windowName", hit.windowName(),
                        "restaurantName", hit.restaurantName(),
                        "price", hit.price(),
                        "description", truncateByCodePoints(hit.description(), 80),
                        "score", hit.score() == null ? null : round4(hit.score())));
                // 在成功检索的同一循环投影卡片，模型仍接收原有裁剪字段。
                replyCards.add(new AiMenuCard(hit.productId(), hit.windowId(), hit.restaurantId(),
                        hit.productName(), hit.windowName(), hit.restaurantName(), hit.price(),
                        hit.imageUrl(), truncateByCodePoints(hit.description(), 80)));
            }
            Map<String, Object> result = map("items", items);
            if (items.isEmpty()) {
                result.put("message", "未检索到匹配菜品");
            }
            return JSON.writeValueAsString(result);
        });
    }

    /**
     * 查询当前用户最近的订单摘要。
     *
     * @param limit 返回条数，1~5，默认 3；声明为 {@link Object} 以容忍小模型的类型抖动
     * @return JSON 字符串，包含最近订单列表
     */
    @Tool(name = "getMyRecentOrders", description = "查询当前登录用户本人最近的订单摘要，包含订单号、窗口、金额、状态、下单时间与商品明细。用户询问「我的订单」「我点了什么」时调用；只能查询当前用户自己的订单。")
    public String getMyRecentOrders(
            @ToolParam(description = "返回条数，请直接传 1 到 5 的整数，默认 3", required = false) Object limit) {
        return run("getMyRecentOrders", digest("limit", limit), () -> {
            int size = clamp(asInt(limit), ORDER_DEFAULT_LIMIT, 1, ORDER_MAX_LIMIT);
            // 状态固定 all：工具不需要按状态筛选，避免模型传入未定义的枚举值。
            ApiResponse<AiOrderPageView> response = orderReadClient.listMyOrders(authorization, "all", null, size);
            AiOrderPageView page = requireData(response, "ORDER_QUERY_FAILED");
            List<Map<String, Object>> orders = new ArrayList<>();
            for (AiOrderSummaryView order : safe(page.items())) {
                if (orders.size() >= size) {
                    break;
                }
                List<Map<String, Object>> items = new ArrayList<>();
                for (AiOrderItemView item : safe(order.items())) {
                    if (items.size() >= ORDER_ITEM_MAX_LINES) {
                        break;
                    }
                    items.add(map(
                            "productName", item.productName(),
                            "quantity", item.quantity(),
                            "unitPrice", item.unitPrice()));
                }
                orders.add(map(
                        "orderId", order.orderId(),
                        "orderNo", order.orderNo(),
                        "windowName", order.windowName(),
                        "status", order.status(),
                        "totalAmount", order.totalAmount(),
                        "payableAmount", order.payableAmount(),
                        "createdAt", order.createdAt(),
                        "items", items));
            }
            Map<String, Object> result = map("orders", orders);
            if (orders.isEmpty()) {
                result.put("message", "当前用户没有订单");
            }
            return JSON.writeValueAsString(result);
        });
    }

    /**
     * 查询当前用户的购物车汇总。
     *
     * @return JSON 字符串，包含购物车件数、金额与按窗口分组的商品条目
     */
    @Tool(name = "getCartSummary", description = "查询当前登录用户的购物车内容，返回各窗口下的菜品、数量、价格、勾选与可售状态以及合计金额。用户询问「我购物车里有什么」「购物车多少钱」时调用。")
    public String getCartSummary() {
        return run("getCartSummary", "userId=<current>", () -> {
            ApiResponse<AiCartView> response = cartReadClient.getMyCart(authorization);
            AiCartView cart = requireData(response, "CART_QUERY_FAILED");
            List<Map<String, Object>> windows = new ArrayList<>();
            int remaining = CART_ITEM_MAX_LINES;
            for (AiCartWindowView window : safe(cart.windows())) {
                List<Map<String, Object>> items = new ArrayList<>();
                for (AiCartItemView item : safe(window.items())) {
                    if (remaining <= 0) {
                        break;
                    }
                    remaining--;
                    items.add(map(
                            "productName", item.productName(),
                            "quantity", item.quantity(),
                            "checked", item.checked(),
                            "available", item.available(),
                            "unavailableReason", item.unavailableReason(),
                            "unitPrice", item.unitPrice(),
                            "lineAmount", item.lineAmount()));
                }
                windows.add(map(
                        "windowId", window.windowId(),
                        "windowActive", window.windowActive(),
                        "checkedAmount", window.checkedAmount(),
                        "items", items));
            }
            Map<String, Object> result = map(
                    "totalQuantity", cart.totalQuantity(),
                    "checkedQuantity", cart.checkedQuantity(),
                    "checkedAmount", cart.checkedAmount(),
                    "windows", windows);
            if (windows.isEmpty()) {
                result.put("message", "购物车为空");
            }
            return JSON.writeValueAsString(result);
        });
    }

    /**
     * 查询当前用户持有的优惠券。
     *
     * @return JSON 字符串，包含优惠券列表
     */
    @Tool(name = "getMyCoupons", description = "查询当前登录用户持有的优惠券，返回券标题、使用门槛、优惠金额、适用范围、有效期与状态。用户询问「我有哪些券」「优惠券能不能用」时调用。")
    public String getMyCoupons() {
        return run("getMyCoupons", "userId=<current>", () -> {
            ApiResponse<List<AiUserCouponView>> response = couponReadClient.listMyCoupons(authorization);
            List<AiUserCouponView> coupons = requireData(response, "COUPON_QUERY_FAILED");
            List<Map<String, Object>> items = new ArrayList<>();
            for (AiUserCouponView coupon : safe(coupons)) {
                if (items.size() >= COUPON_MAX_ITEMS) {
                    break;
                }
                items.add(map(
                        "userCouponId", coupon.userCouponId(),
                        "title", coupon.title(),
                        "minSpend", coupon.minSpend(),
                        "discountAmount", coupon.discountAmount(),
                        "scopeType", coupon.scopeType(),
                        "validUntil", coupon.validUntil(),
                        "status", coupon.status()));
            }
            Map<String, Object> result = map("coupons", items);
            if (items.isEmpty()) {
                result.put("message", "当前用户没有优惠券");
            }
            return JSON.writeValueAsString(result);
        });
    }

    /**
     * 查询当前营业中的窗口列表。
     *
     * @param keyword 窗口名称或位置的筛选关键词，可为空，最多 30 字；声明为 {@link Object}
     *                以容忍小模型把字符串参数传成对象、数组或数字等类型
     * @return JSON 字符串，包含营业窗口列表
     */
    @Tool(name = "getOpenWindows", description = "查询当前营业中的食堂窗口列表，可按窗口名称或位置筛选。用户询问「现在哪些窗口开着」「某窗口营业吗」时调用。")
    public String getOpenWindows(
            @ToolParam(description = "窗口名称或位置关键词，请直接传字符串，可选", required = false) Object keyword) {
        return run("getOpenWindows", digest("keyword", keyword), () -> {
            ApiResponse<List<AiWindowView>> response = productReadClient.listWindows(authorization);
            List<AiWindowView> windows = requireData(response, "WINDOW_QUERY_FAILED");
            String normalizedKeyword = truncateByCodePoints(asText(keyword).trim(), WINDOW_KEYWORD_MAX_CHARS)
                    .toLowerCase(Locale.ROOT);
            List<Map<String, Object>> items = new ArrayList<>();
            for (AiWindowView window : safe(windows)) {
                if (items.size() >= WINDOW_MAX_ITEMS) {
                    break;
                }
                // 只返回营业中的窗口；营业标记为空按停业处理，避免把未知状态说成营业。
                if (window.isOpen() == null || window.isOpen() != 1) {
                    continue;
                }
                if (!normalizedKeyword.isEmpty() && !matchesKeyword(window, normalizedKeyword)) {
                    continue;
                }
                items.add(map(
                        "windowId", window.windowId(),
                        "windowName", window.windowName(),
                        "restaurantId", window.restaurantId(),
                        "location", window.location(),
                        "description", truncateByCodePoints(window.description(), 60)));
            }
            Map<String, Object> result = map("windows", items);
            if (items.isEmpty()) {
                result.put("message", normalizedKeyword.isEmpty() ? "当前没有营业中的窗口" : "未找到匹配的营业窗口");
            }
            return JSON.writeValueAsString(result);
        });
    }

    /**
     * 判断窗口是否命中关键词：窗口名、位置与简介任一包含即命中。
     *
     * @param window  窗口视图
     * @param keyword 已转小写的关键词
     * @return 是否命中
     */
    private boolean matchesKeyword(AiWindowView window, String keyword) {
        return containsIgnoreCase(window.windowName(), keyword)
                || containsIgnoreCase(window.location(), keyword)
                || containsIgnoreCase(window.description(), keyword);
    }

    /**
     * 执行一次工具调用并登记审计。
     *
     * <p>所有异常都转换成给模型看的 JSON 错误，避免一次下游失败中断模型调用链；
     * 审计结果只区分成功与失败，并记录错误码便于统计。</p>
     *
     * @param toolName   工具名
     * @param argsDigest 参数摘要
     * @param action     实际业务逻辑
     * @return JSON 字符串
     */
    private String run(String toolName, String argsDigest, Supplier<String> action) {
        long startedAt = System.nanoTime();
        try {
            String result = action.get();
            toolCallLogService.record(userId, sceneCode, toolName, argsDigest,
                    elapsedMillis(startedAt), "SUCCESS", "");
            return result;
        } catch (ToolParameterException exception) {
            toolCallLogService.record(userId, sceneCode, toolName, argsDigest,
                    elapsedMillis(startedAt), "FAILED", "INVALID_ARGUMENT");
            return errorJson(exception.getMessage());
        } catch (DependencyUnavailableException exception) {
            toolCallLogService.record(userId, sceneCode, toolName, argsDigest,
                    elapsedMillis(startedAt), "FAILED", exception.errorCode);
            log.warn("AI 只读工具下游返回失败，tool={}，errorCode={}", toolName, exception.errorCode);
            return errorJson("业务数据暂时无法查询，请稍后再试");
        } catch (RuntimeException exception) {
            String errorCode = classifyFailure(exception);
            toolCallLogService.record(userId, sceneCode, toolName, argsDigest,
                    elapsedMillis(startedAt), "FAILED", errorCode);
            // 只记录异常类型与错误码，不输出可能携带令牌或响应内容的异常文本。
            log.warn("AI 只读工具执行异常，tool={}，errorCode={}，exceptionType={}",
                    toolName, errorCode, exception.getClass().getSimpleName());
            return errorJson("业务数据暂时无法查询，请稍后再试");
        }
    }

    /**
     * 从统一响应中取出数据；远程降级、非成功码或空数据都按依赖不可用处理。
     *
     * @param response  下游统一响应
     * @param errorCode 失败时记录的错误码
     * @param <T>       数据类型
     * @return 响应数据
     */
    private <T> T requireData(ApiResponse<T> response, String errorCode) {
        if (response == null || !SUCCESS_CODE.equals(response.getCode()) || response.getData() == null) {
            throw new DependencyUnavailableException(errorCode);
        }
        return response.getData();
    }

    /**
     * 归类未预期异常的错误码。
     *
     * <p>Feign 远程失败与熔断拒绝按依赖错误归类；业务异常保留自身错误码；
     * 其余归为工具执行失败。仅根据类型判断，不读取异常消息内容。</p>
     *
     * @param exception 运行时异常
     * @return 错误码
     */
    private String classifyFailure(RuntimeException exception) {
        if (exception instanceof BusinessException businessException
                && businessException.getErrorCode() != null) {
            return businessException.getErrorCode().code();
        }
        String typeName = exception.getClass().getName();
        if (typeName.contains("Feign") || typeName.contains("BlockException")
                || typeName.contains("Sentinel")) {
            return "AI_TOOL_DEPENDENCY";
        }
        return "AI_TOOL_FAILED";
    }

    /**
     * 构造错误 JSON。
     *
     * @param message 给模型看的简短错误说明
     * @return JSON 字符串
     */
    private String errorJson(String message) {
        return JSON.writeValueAsString(map("error", message));
    }

    /**
     * 参数摘要：只包含工具关键入参与截断后的值，手机号脱敏，最长 180 字符。
     *
     * @param keyValues 交替出现的参数名与值
     * @return 参数摘要
     */
    private String digest(Object... keyValues) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index + 1 < keyValues.length; index += 2) {
            if (!builder.isEmpty()) {
                builder.append(", ");
            }
            builder.append(keyValues[index]).append('=').append(summarizeValue(keyValues[index + 1]));
        }
        String masked = PHONE_PATTERN.matcher(builder.toString()).replaceAll("$1****$2");
        return truncateByCodePoints(masked, 180);
    }

    /**
     * 把单个参数值整理为单行、限长文本；空值统一写成 {@code <unset>}。
     *
     * @param value 参数值
     * @return 摘要文本
     */
    private String summarizeValue(Object value) {
        if (value == null) {
            return "<unset>";
        }
        String text = String.valueOf(value).replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return truncateByCodePoints(text, 40);
    }

    /**
     * 把模型传入的任意参数值收敛为标量。
     *
     * <p>本地小模型（qwen2.5:1.5b）在工具调用时会把本应是字符串的入参传成 JSON 对象
     * 或数组，若方法签名直接用 String/Integer，Jackson 在进入方法体之前就会抛
     * MismatchedInputException，导致工具审计也无法记录。这里先做归一化：对象取常见
     * 语义键或首个字段，数组取首个元素，标量原样返回，最终只交给业务一层标量值。</p>
     *
     * @param value 模型传入的原始值，可为空
     * @return 标量值；无法解析时返回 {@code null}
     */
    private Object unwrapScalar(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            // 模型有时把「参数名 -> 值」整体当成一个对象传入，优先取常见语义键。
            for (String key : new String[]{"keyword", "query", "value", "text", "name", "limit", "topK"}) {
                if (map.containsKey(key)) {
                    return unwrapScalar(map.get(key));
                }
            }
            // 否则取第一个字段值，避免直接把整个对象.toString 塞给下游。
            for (Object nested : map.values()) {
                Object scalar = unwrapScalar(nested);
                if (scalar != null) {
                    return scalar;
                }
            }
            return null;
        }
        if (value instanceof List<?> list) {
            return list.isEmpty() ? null : unwrapScalar(list.get(0));
        }
        return value;
    }

    /**
     * 参数值转文本：先收敛为标量，再转字符串。
     *
     * @param value 模型传入的原始值，可为空
     * @return 文本；无法解析时返回空字符串
     */
    private String asText(Object value) {
        Object scalar = unwrapScalar(value);
        return scalar == null ? "" : String.valueOf(scalar);
    }

    /**
     * 参数值转整数：先收敛为标量，再按数字解析；解析失败返回 {@code null} 交给调用方用默认值。
     *
     * @param value 模型传入的原始值，可为空
     * @return 整数或 {@code null}
     */
    private Integer asInt(Object value) {
        Object scalar = unwrapScalar(value);
        if (scalar == null) {
            return null;
        }
        if (scalar instanceof Number number) {
            return number.intValue();
        }
        if (scalar instanceof Boolean bool) {
            return bool ? 1 : 0;
        }
        try {
            return Integer.valueOf(String.valueOf(scalar).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * 夹取整数范围；空值使用默认值。
     *
     * @param value        原始值，可为空
     * @param defaultValue 默认值
     * @param min          最小值
     * @param max          最大值
     * @return 夹取后的值
     */
    private int clamp(Integer value, int defaultValue, int min, int max) {
        if (value == null) {
            return defaultValue;
        }
        return Math.max(min, Math.min(max, value));
    }

    /**
     * 按 Unicode 码点截断文本，避免劈开代理对。
     *
     * @param text     原文，可为空
     * @param maxChars 最大码点数
     * @return 截断后的文本；原文为空时返回空字符串
     */
    private String truncateByCodePoints(String text, int maxChars) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= maxChars) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxChars));
    }

    /**
     * 空列表安全包装。
     *
     * @param list 原列表，可为空
     * @param <T>  元素类型
     * @return 非空列表
     */
    private <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }

    /**
     * 忽略大小写包含判断。
     *
     * @param text    原文本，可为空
     * @param keyword 已转小写的关键词
     * @return 是否包含
     */
    private boolean containsIgnoreCase(String text, String keyword) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(keyword);
    }

    /**
     * 相似度保留 4 位小数，减少给模型的无关精度。
     *
     * @param value 原始值
     * @return 四舍五入后的值
     */
    private double round4(double value) {
        return Math.round(value * 10000.0d) / 10000.0d;
    }

    /**
     * 计算从起始纳秒到当前的毫秒耗时，最小为 0。
     *
     * @param startedAt 起始纳秒时间戳
     * @return 毫秒耗时
     */
    private long elapsedMillis(long startedAt) {
        return Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
    }

    /**
     * 构造保持插入顺序的映射，便于结果 JSON 稳定展示字段顺序。
     *
     * @param keyValues 交替出现的键与值
     * @return 映射
     */
    private Map<String, Object> map(Object... keyValues) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index + 1 < keyValues.length; index += 2) {
            result.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
        }
        return result;
    }

    /**
     * 工具参数非法异常：转换为给模型看的错误 JSON，审计记为参数错误。
     */
    private static final class ToolParameterException extends RuntimeException {

        /**
         * 创建参数异常。
         *
         * @param message 简短错误说明
         */
        private ToolParameterException(String message) {
            super(message);
        }
    }

    /**
     * 下游依赖不可用异常：统一响应非成功、数据为空或降级时抛出。
     */
    private static final class DependencyUnavailableException extends RuntimeException {

        /**
         * 审计错误码。
         */
        private final String errorCode;

        /**
         * 创建依赖异常。
         *
         * @param errorCode 审计错误码
         */
        private DependencyUnavailableException(String errorCode) {
            super(errorCode);
            this.errorCode = errorCode;
        }
    }
}
