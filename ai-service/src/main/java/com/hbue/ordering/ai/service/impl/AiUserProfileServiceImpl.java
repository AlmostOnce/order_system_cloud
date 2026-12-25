package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.client.AiOrderReadClient;
import com.hbue.ordering.ai.client.dto.AiOrderItemView;
import com.hbue.ordering.ai.client.dto.AiOrderPageView;
import com.hbue.ordering.ai.client.dto.AiOrderSummaryView;
import com.hbue.ordering.ai.config.AiUserProfileProperties;
import com.hbue.ordering.ai.mapper.AiUserProfileMapper;
import com.hbue.ordering.ai.model.AiUserProfileDO;
import com.hbue.ordering.ai.service.AiUserProfileService;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.ticket.TicketTextSanitizer;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.support.TasteTagVocabulary;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用户画像摘要服务实现。
 *
 * <p><b>数据来源纪律</b>：只读取 order-service 的 {@code /orders/list}（透传当前用户 Bearer Token，
 * 服务端按令牌身份过滤本人订单），并在受控次数内回查 {@code /orders/{orderId}} 详情获取菜品明细与
 * 实选规格文字快照（列表接口不返回 items）；不查模型历史自述、不信任
 * 客户端传来的偏好参数，也不读取或拼接订单号、手机号、地址、备注。</p>
 *
 * <p><b>口味准确性边界</b>：商品 {@code tasteTags} 是可选规格全集（一道菜同时含微辣/中辣选项会两个都有），
 * 因此不用它归因用户口味；只用 {@code specificationText} 中用户<strong>实选</strong>的「组名：选项名」
 * 经 {@link TasteTagVocabulary#normalize(String, String)} 映射到受控编码，再转中文标签。
 * 用户没有显式忌口事实源时 {@code avoidTags} 一律留空，绝不从「没点过某类菜」猜测忌口。</p>
 *
 * <p><b>失效与降级</b>：落库画像 TTL 默认 7 天，过期即不入模并重算；冷启动（有效订单 &lt; minOrders）
 * 不写空画像，改用短时内存负缓存避免每轮对话都打订单服务。若 V20 建表尚未由管理员执行导致读写报 SQL 异常，
 * 捕获后按内存短缓存返回派生结果并记 WARN，对话链路照常运行。订单服务超时/不可用同样降级为空画像。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class AiUserProfileServiceImpl implements AiUserProfileService {

    private static final Logger log = LoggerFactory.getLogger(AiUserProfileServiceImpl.class);

    /**
     * 计入派生的有效订单状态：已支付及后续履约状态；排除待支付、已取消与整单已退款。
     *
     * <p>取值必须与 order-service {@code OrderStatus#getLabel()} 的中文状态值一致：
     * 订单库与 {@code /orders/list} 接口返回的都是中文标签（如「已支付」「已完成」），
     * 不是枚举名 {@code PAID}/{@code COMPLETED}。若写成英文编码，真实订单会被全部过滤掉，
     * 画像永远停留在冷启动空结果。</p>
     */
    private static final Set<String> VALID_STATUSES = Set.of("已支付", "制作中", "待取货", "已完成");

    /** 单行菜品数量权重上限，防止一次团购大量同品把口味占比极端拉高。 */
    private static final int MAX_ITEM_WEIGHT_PER_LINE = 5;

    /** 内存负缓存最大条目数，超过后触发清理过期项并拒绝继续膨胀。 */
    private static final int MAX_MEMORY_CACHE_SIZE = 2000;

    /** 价格带分桶边界与中文标签（按从低到高顺序）。 */
    private static final List<Map.Entry<BigDecimal, String>> PRICE_BUCKETS = List.of(
            Map.entry(new BigDecimal("10"), "10元以下"),
            Map.entry(new BigDecimal("20"), "10–20元"),
            Map.entry(new BigDecimal("30"), "20–30元"),
            Map.entry(new BigDecimal("50"), "30–50元"),
            Map.entry(new BigDecimal("999999"), "50元以上")
    );

    /**
     * 受控口味编码 → 入模中文标签反向映射。与 {@link TasteTagVocabulary} 收录的编码一一对应，
     * 不在这里维护的词表外编码一律丢弃，保证入模文本绝不会出现 {@code SPICE:LIGHT} 之类的内部编码。
     */
    private static final Map<String, String> TAG_LABELS = Map.ofEntries(
            Map.entry("SPICE:NONE", "不辣"), Map.entry("SPICE:LIGHT", "微辣"),
            Map.entry("SPICE:MEDIUM", "中辣"), Map.entry("SPICE:HOT", "辣味"),
            Map.entry("SUGAR:NONE", "无糖"), Map.entry("SUGAR:LOW", "少糖"),
            Map.entry("SUGAR:HALF", "半糖"), Map.entry("SUGAR:REGULAR", "正常糖"),
            Map.entry("TEMP:HOT", "热饮热食"), Map.entry("TEMP:WARM", "温食"),
            Map.entry("TEMP:ROOM", "常温"), Map.entry("TEMP:NO_ICE", "去冰"),
            Map.entry("TEMP:LESS_ICE", "少冰"), Map.entry("TEMP:REGULAR_ICE", "正常冰"),
            Map.entry("TEMP:MORE_ICE", "多冰"), Map.entry("FLAVOR:ORIGINAL", "原味"),
            Map.entry("FLAVOR:LIGHT", "清淡"), Map.entry("FLAVOR:AROMATIC_SPICY", "香辣"),
            Map.entry("FLAVOR:SOUR_SPICY", "酸辣"), Map.entry("FLAVOR:NUMBING_SPICY", "麻辣"),
            Map.entry("FLAVOR:GARLIC", "蒜香"), Map.entry("FLAVOR:SCALLION", "葱香"),
            Map.entry("FLAVOR:SAUCE", "酱香"), Map.entry("FLAVOR:CURRY", "咖喱"),
            Map.entry("FLAVOR:CUMIN", "孜然"), Map.entry("FLAVOR:BLACK_PEPPER", "黑椒"),
            Map.entry("FLAVOR:SALT_PEPPER", "椒盐"), Map.entry("FLAVOR:FIVE_SPICE", "五香"),
            Map.entry("FLAVOR:BARBECUE", "烧烤"), Map.entry("FLAVOR:TOMATO", "番茄"),
            Map.entry("FLAVOR:SWEET_SOUR", "酸甜"), Map.entry("FLAVOR:CHEESE", "芝士"),
            Map.entry("FLAVOR:SALTED_EGG_YOLK", "咸蛋黄")
    );

    /** 画像表数据访问。 */
    private final AiUserProfileMapper profileMapper;

    /** 订单只读客户端（透传用户令牌）。 */
    private final AiOrderReadClient orderReadClient;

    /** 画像配置。 */
    private final AiUserProfileProperties properties;

    /**
     * 短时内存缓存：存放冷启动空结果（负缓存）与画像表暂不可写时的派生结果，避免每轮对话重复调订单服务。
     * key=userId，value=（摘要文本，过期时间点）。摘要为空串时表示负缓存命中。
     */
    private final ConcurrentHashMap<Long, CachedEntry> memoryCache = new ConcurrentHashMap<>();

    /**
     * 创建画像服务。
     *
     * @param profileMapper  画像 Mapper
     * @param orderReadClient 订单只读客户端
     * @param properties     画像配置
     */
    public AiUserProfileServiceImpl(AiUserProfileMapper profileMapper, AiOrderReadClient orderReadClient,
                                    AiUserProfileProperties properties) {
        this.profileMapper = profileMapper;
        this.orderReadClient = orderReadClient;
        this.properties = properties;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String resolveProfileSummary(long userId, String authorization) {
        if (!properties.isEnabled() || userId <= 0) {
            return "";
        }
        LocalDateTime now = LocalDateTime.now();

        // 1. 先读画像快照表：未过期行直接返回（含 TTL 内已缓存的结果）；过期行不返回，转入重算。
        try {
            AiUserProfileDO row = profileMapper.selectByUserId(userId);
            if (row != null && row.getExpiresAt() != null && row.getExpiresAt().isAfter(now)) {
                return cleanSummary(row.getProfileSummary());
            }
        } catch (RuntimeException exception) {
            // 画像表尚未创建或数据库短暂异常：继续走派生 + 内存缓存兜底，不让画像故障阻断对话。
            log.warn("读取用户画像快照失败，降级到派生缓存，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
        }

        // 2. 内存短缓存（负缓存或降级派生结果）仍新鲜时直接复用。
        CachedEntry cached = memoryCache.get(userId);
        if (cached != null) {
            if (cached.expiresAt().isAfter(now)) {
                return cached.summary();
            }
            memoryCache.remove(userId, cached);
        }

        // 3. 从真实订单派生；无用户令牌或下游不可用时返回空画像。
        DerivedResult derived = deriveFromOrders(userId, authorization, now);
        if (derived == null) {
            return "";
        }

        if (derived.validOrderCount() < properties.getMinOrders() || derived.summary().isBlank()) {
            // 冷启动按设计不落空画像行，但写短时负缓存，避免用户在有效期内每发一句话都查订单。
            putMemoryCache(userId, "", now.plusMinutes(properties.getEmptyCacheMinutes()));
            return "";
        }

        // 4. 回填画像表，设置统一 TTL；写库失败（例如 V20 尚未执行）时仍返回本次派生摘要并用内存缓存承接。
        LocalDateTime expiresAt = now.plusDays(properties.getTtlDays());
        AiUserProfileDO row = new AiUserProfileDO();
        row.setUserId(userId);
        row.setFavoriteWindowIds(String.join(",", derived.favoriteWindowIds().stream()
                .limit(5).map(String::valueOf).toList()));
        row.setTasteTags(String.join(",", derived.tasteLabels()));
        row.setPriceBand(derived.priceBand());
        row.setAvoidTags("");
        row.setProfileSummary(derived.summary());
        row.setSourceWindowAt(now);
        row.setExpiresAt(expiresAt);
        try {
            profileMapper.upsert(row);
        } catch (RuntimeException exception) {
            log.warn("写入用户画像快照失败，暂用内存缓存承接，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            putMemoryCache(userId, derived.summary(), now.plusMinutes(properties.getEmptyCacheMinutes()));
            return derived.summary();
        }
        // 画像表刚写入成功，清掉可能存在的旧负缓存，下一轮直接读表即可。
        memoryCache.remove(userId);
        return derived.summary();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void deleteProfile(long userId) {
        if (userId <= 0) {
            return;
        }
        memoryCache.remove(userId);
        profileMapper.deleteByUserId(userId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int cleanupExpired() {
        int total = 0;
        try {
            // 最多 10 批、每批 500 行，单次任务上限 5000 行，避免过期积压时单事务过大或长时间占用数据库。
            for (int batch = 0; batch < 10; batch++) {
                int deleted = profileMapper.deleteExpiredBatch(LocalDateTime.now(), 500);
                total += deleted;
                if (deleted < 500) {
                    break;
                }
            }
            // 顺带清理内存中已过期条目，防止长期运行无界增长。
            LocalDateTime now = LocalDateTime.now();
            memoryCache.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        } catch (RuntimeException exception) {
            log.warn("清理过期用户画像失败，exceptionType={}", exception.getClass().getSimpleName());
        }
        return total;
    }

    /** 写入内存缓存；满容量时先剔除过期项，仍满则不缓存（宁可下次重算也不无界占用内存）。 */
    private void putMemoryCache(long userId, String summary, LocalDateTime expiresAt) {
        if (memoryCache.size() >= MAX_MEMORY_CACHE_SIZE && !memoryCache.containsKey(userId)) {
            LocalDateTime now = LocalDateTime.now();
            memoryCache.entrySet().removeIf(e -> !e.getValue().expiresAt().isAfter(now));
            if (memoryCache.size() >= MAX_MEMORY_CACHE_SIZE) {
                return;
            }
        }
        memoryCache.put(userId, new CachedEntry(summary, expiresAt));
    }

    /** 清洗落库或派生的摘要：去控制字符与伪造标签，并按配置字符上限安全截断（不劈开代理对）。 */
    private String cleanSummary(String raw) {
        String clean = TicketTextSanitizer.sanitize(raw);
        return TicketTextSanitizer.limitUtf16Length(clean, properties.getMaxSummaryChars());
    }

    /**
     * 基于当前用户最近订单派生画像快照。
     *
     * @return 派生结果；无令牌、订单服务异常或无订单数据时返回 null（不抛给调用方）
     */
    private DerivedResult deriveFromOrders(long userId, String authorization, LocalDateTime now) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        List<AiOrderSummaryView> orders = new ArrayList<>();
        String cursor = null;
        try {
            for (int page = 0; page < properties.getOrderMaxPages(); page++) {
                ApiResponse<AiOrderPageView> response =
                        orderReadClient.listMyOrders(authorization, "all", cursor, properties.getOrderPageSize());
                if (response == null || response.getData() == null) {
                    break;
                }
                AiOrderPageView data = response.getData();
                if (data.items() != null) {
                    orders.addAll(data.items());
                }
                if (!Boolean.TRUE.equals(data.hasMore()) || data.nextCursor() == null
                        || data.nextCursor().isBlank() || data.nextCursor().equals(cursor)) {
                    break;
                }
                cursor = data.nextCursor();
            }
        } catch (FeignException exception) {
            log.warn("派生用户画像读取订单服务失败，userId={}，httpStatus={}", userId, exception.status());
            return null;
        } catch (BusinessException exception) {
            log.warn("派生用户画像读取订单返回业务异常，userId={}，code={}", userId, exception.getErrorCode());
            return null;
        } catch (RuntimeException exception) {
            log.warn("派生用户画像读取订单异常，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            return null;
        }

        LocalDateTime cutoff = now.minusDays(properties.getLookbackDays());
        // 窗口统计：计数用于排序，名称取最近出现且脱敏清洗后的窗口名。
        Map<Long, Integer> windowOrderCounts = new HashMap<>();
        Map<Long, String> windowNames = new LinkedHashMap<>();
        Map<String, Integer> tasteScores = new TreeMap<>();
        List<BigDecimal> amounts = new ArrayList<>();
        // 详情回查预算：列表接口不返回菜品明细，只为有效订单回查详情，且总数受配置上限约束，
        // 避免一次画像重算把订单服务打满。
        int detailBudget = properties.getDetailMaxOrders();

        for (AiOrderSummaryView order : orders) {
            if (order == null || !isValidOrder(order, cutoff)) {
                continue;
            }
            int counted = 1;
            // 统计窗口出现频次；无有效窗口编号时跳过窗口聚合但仍计入金额统计。
            if (order.windowId() != null && order.windowId() > 0) {
                windowOrderCounts.merge(order.windowId(), counted, Integer::sum);
                String cleanWindow = cleanLabel(order.windowName(), 10);
                if (!cleanWindow.isEmpty()) {
                    windowNames.putIfAbsent(order.windowId(), cleanWindow);
                }
            }
            if (order.payableAmount() != null && order.payableAmount().signum() >= 0) {
                amounts.add(order.payableAmount());
            }
            // 列表页 items 为空时按预算回查详情读取实选规格；详情失败只跳过该单口味，不影响窗口与金额统计。
            List<AiOrderItemView> items = order.items();
            if ((items == null || items.isEmpty()) && order.orderId() != null && detailBudget > 0) {
                detailBudget--;
                items = fetchOrderItems(order.orderId(), authorization);
            }
            accumulateItemTastes(items, tasteScores);
        }

        // 有效订单样本数以「状态/时间在有效期内且实付金额非负」为准，供冷启动最小订单数判断。
        int effectiveValidOrders = (int) orders.stream()
                .filter(o -> isValidOrder(o, cutoff))
                .filter(o -> o.payableAmount() != null && o.payableAmount().signum() >= 0)
                .count();
        int validOrders = effectiveValidOrders;

        List<Map.Entry<Long, Integer>> sortedWindows = new ArrayList<>(windowOrderCounts.entrySet()).stream()
                .sorted(Map.Entry.<Long, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(5)
                .toList();

        List<Long> topWindowIds = sortedWindows.stream().map(Map.Entry::getKey).toList();
        List<String> topWindowNames = topWindowIds.stream()
                .limit(properties.getSummaryTopWindows())
                .map(id -> windowNames.getOrDefault(id, ""))
                .filter(name -> !name.isBlank())
                .toList();

        List<String> topTasteLabels = tasteScores.entrySet().stream()
                .filter(e -> e.getValue() >= 2)
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(properties.getSummaryTopTastes())
                .map(e -> TAG_LABELS.get(e.getKey()))
                .filter(label -> label != null && !label.isBlank())
                .toList();

        String priceBand = amounts.isEmpty() ? "" : dominantPriceBand(amounts);
        String summary = buildSummary(topWindowNames, topTasteLabels, priceBand);
        return new DerivedResult(validOrders, summary, topWindowIds, topTasteLabels, priceBand);
    }

    /** 判断订单是否属于近 lookbackDays 天内的有效已支付/履约订单。 */
    private boolean isValidOrder(AiOrderSummaryView order, LocalDateTime cutoff) {
        if (order == null || order.status() == null || !VALID_STATUSES.contains(order.status())) {
            return false;
        }
        LocalDateTime createdAt = parseDateTime(order.createdAt());
        return createdAt != null && createdAt.isAfter(cutoff);
    }

    /**
     * 回查单笔订单详情以读取菜品明细与实选规格文字快照。
     *
     * <p>列表接口不返回 items，口味标签只能从详情里拿。下游异常、越权或订单已被清理时
     * 记录 WARN 并返回 null，调用方跳过该单口味统计，不让单笔详情失败拖垮整次画像派生。</p>
     *
     * @param orderId       订单主键
     * @param authorization 透传的用户令牌
     * @return 菜品明细；读取失败或无明细时返回 null
     */
    private List<AiOrderItemView> fetchOrderItems(Long orderId, String authorization) {
        try {
            ApiResponse<AiOrderSummaryView> response = orderReadClient.getMyOrderDetail(authorization, orderId);
            if (response == null || response.getData() == null) {
                return null;
            }
            return response.getData().items();
        } catch (FeignException exception) {
            log.warn("派生用户画像读取订单详情失败，orderId={}，httpStatus={}", orderId, exception.status());
            return null;
        } catch (BusinessException exception) {
            log.warn("派生用户画像读取订单详情返回业务异常，orderId={}，code={}",
                    orderId, exception.getErrorCode());
            return null;
        } catch (RuntimeException exception) {
            log.warn("派生用户画像读取订单详情异常，orderId={}，exceptionType={}",
                    orderId, exception.getClass().getSimpleName());
            return null;
        }
    }

    /** 兼容 ISO（yyyy-MM-ddTHH:mm:ss）与空格分隔格式的订单时间解析；解析失败按无效订单处理。 */
    private LocalDateTime parseDateTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (DateTimeParseException first) {
            try {
                // 兼容只精确到分钟的串（如 2026-12-01T12:30）。
                return LocalDateTime.parse(trimmed.substring(0, Math.min(16, trimmed.length())),
                        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
            } catch (DateTimeParseException second) {
                return null;
            }
        }
    }

    /**
     * 从订单明细的实选规格文字快照累计口味分数。
     * 只接受 {@code specificationText} 中能经 TasteTagVocabulary 归一化成功的组合，
     * 未识别文本（如商家自定义「加葱」等无受控映射的备注）直接忽略。
     */
    private void accumulateItemTastes(List<AiOrderItemView> items, Map<String, Integer> scores) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (AiOrderItemView item : items) {
            if (item == null || item.specificationText() == null || item.specificationText().isBlank()) {
                continue;
            }
            int qty = item.quantity() == null ? 1 : item.quantity();
            int refunded = item.refundedQuantity() == null ? 0 : item.refundedQuantity();
            int netQty = Math.min(MAX_ITEM_WEIGHT_PER_LINE, Math.max(0, qty - refunded));
            if (netQty <= 0) {
                continue;
            }
            for (String segment : item.specificationText().split("；")) {
                int colon = segment.indexOf('：');
                if (colon <= 0 || colon >= segment.length() - 1) {
                    continue;
                }
                String groupName = segment.substring(0, colon).trim();
                String optionName = segment.substring(colon + 1).trim();
                String code = TasteTagVocabulary.normalize(groupName, optionName);
                if (code != null && TAG_LABELS.containsKey(code)) {
                    scores.merge(code, netQty, Integer::sum);
                }
            }
        }
    }

    /** 计算订单实付金额的价格带众数（出现次数最多的分桶，并列时取较低价格桶）。 */
    private String dominantPriceBand(List<BigDecimal> amounts) {
        Map<String, Integer> bucketCounts = new HashMap<>();
        for (BigDecimal amount : amounts) {
            String label = bucketLabel(amount);
            bucketCounts.merge(label, 1, Integer::sum);
        }
        // 出现次数优先；次数相同时取价格更低的桶（列表顺序即价格从低到高）。
        String best = "";
        int bestCount = -1;
        for (Map.Entry<BigDecimal, String> bucket : PRICE_BUCKETS) {
            int count = bucketCounts.getOrDefault(bucket.getValue(), 0);
            if (count > bestCount) {
                best = bucket.getValue();
                bestCount = count;
            }
        }
        return best;
    }

    private String bucketLabel(BigDecimal amount) {
        for (Map.Entry<BigDecimal, String> bucket : PRICE_BUCKETS) {
            if (amount.compareTo(bucket.getKey()) < 0) {
                return bucket.getValue();
            }
        }
        return "50元以上";
    }

    /**
     * 拼装画像摘要并按预算逐段截断，保证完整短句优先、绝不把某一段截成半个词或超过字符上限。
     * 文案只陈述可观测事实，不含订单号、用户编号、手机号或「不爱吃/忌口」等推断词。
     */
    private String buildSummary(List<String> windowNames, List<String> tasteLabels, String priceBand) {
        List<String> segments = new ArrayList<>();
        if (!windowNames.isEmpty()) {
            segments.add("常点窗口：" + String.join("、", windowNames));
        }
        if (!tasteLabels.isEmpty()) {
            segments.add("常选口味：" + String.join("、", tasteLabels));
        }
        if (!priceBand.isEmpty()) {
            segments.add("常点价格带：" + priceBand);
        }
        StringBuilder result = new StringBuilder();
        int budget = properties.getMaxSummaryChars() - 1; // 预留句号位置
        for (String segment : segments) {
            int extra = result.length() == 0 ? segment.length() : segment.length() + 1;
            if (result.length() + extra > budget) {
                continue;
            }
            if (result.length() > 0) {
                result.append('；');
            }
            result.append(segment);
        }
        if (result.length() == 0) {
            return "";
        }
        return result.append('。').toString();
    }

    /** 清洗窗口名等外部文本标签：脱敏、去控制字符、去分隔符，避免破坏摘要段落结构。 */
    private String cleanLabel(String raw, int maxChars) {
        if (raw == null) {
            return "";
        }
        String clean = TicketTextSanitizer.sanitize(raw).replaceAll("[；;、\\n\\r]", " ");
        return TicketTextSanitizer.limitUtf16Length(clean, maxChars).strip();
    }

    /** 内存缓存项：摘要为空串表示「已知冷启动/无画像」负缓存。 */
    private record CachedEntry(String summary, LocalDateTime expiresAt) {
    }

    /** 派生结果快照（与落库列解耦的内部值对象）。 */
    private record DerivedResult(int validOrderCount, String summary, List<Long> favoriteWindowIds,
                                 List<String> tasteLabels, String priceBand) {
    }
}
