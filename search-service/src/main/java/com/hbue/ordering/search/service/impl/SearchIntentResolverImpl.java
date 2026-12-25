package com.hbue.ordering.search.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.product.api.support.SearchContextSlotMerger;
import com.hbue.ordering.product.api.support.SearchIntentNormalizer;
import com.hbue.ordering.product.api.support.TasteTagVocabulary;
import com.hbue.ordering.search.client.AiSearchIntentClient;
import com.hbue.ordering.search.config.SearchHybridProperties;
import com.hbue.ordering.search.service.SearchIntentResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 检索意图解析实现。
 *
 * <p>流程：查询理解开关判断 → 归一化查询文本并查缓存 → 未命中则调用 AI 服务 →
 * 校验归一化 → 回写缓存。缓存只保存结构化意图与词表版本，不保存用户查询原文。</p>
 *
 * <p><b>缓存与失败的关系</b>：只有解析成功的结果才写缓存，失败与超时不写，避免把
 * 「这次没解析出来」固化 24 小时。缓存里的意图带词表版本，词表升级后旧缓存自动失效，
 * 不会出现「模型按新词表输出、缓存里还是旧标签」的错配。</p>
 *
 * <p>缓存不可用时直接跳过缓存继续解析，Redis 故障只是失去加速，不影响搜索可用性。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class SearchIntentResolverImpl implements SearchIntentResolver {

    /**
     * 日志对象。只记录降级原因与耗时，不记录用户查询正文。
     */
    private static final Logger log = LoggerFactory.getLogger(SearchIntentResolverImpl.class);

    /**
     * 意图缓存键前缀，完整键形如 {@code search:intent:{sha256}}。
     */
    private static final String CACHE_PREFIX = "search:intent:";

    /**
     * 意图缓存中的结构。
     *
     * <p>公开该结构是为了让缓存的序列化与反序列化都能定位到同一个类型：私有嵌套类型在
     * 反序列化时需要额外的可访问性处理，容易在不同版本上表现不一致。</p>
     *
     * <p>缓存命中时不会再调用 ai-service，本地无法实时获知最新 Prompt 版本，因此词表版本
     * 变化自动失效；Prompt 版本只记录用于追溯，若 Prompt 修改需立即生效，应清理
     * {@code search:intent:*} 键或等待 TTL 到期（默认 24 小时），不宣称 Prompt 变更会自动击穿缓存。</p>
     *
     * @param version       词表版本；与当前词表不一致时缓存视为失效
     * @param promptVersion 生成该意图时的 Prompt 版本号，旧格式缓存无此字段时为 null
     * @param intent        结构化检索意图
     */
    public record CachedIntent(String version, Integer promptVersion, SearchIntent intent) {
    }

    /**
     * 查询理解客户端。
     */
    private final AiSearchIntentClient client;

    /**
     * Redis 操作组件，只用于意图缓存这一加速手段。
     */
    private final RedisOperationsService redis;

    /**
     * 混合检索配置。
     */
    private final SearchHybridProperties properties;

    /**
     * JSON 序列化组件。
     */
    private final ObjectMapper json;

    /**
     * 创建意图解析服务。
     *
     * @param client     查询理解客户端
     * @param redis      Redis 操作组件
     * @param properties 混合检索配置
     * @param json       JSON 序列化组件
     */
    public SearchIntentResolverImpl(AiSearchIntentClient client, RedisOperationsService redis,
                                     SearchHybridProperties properties, ObjectMapper json) {
        this.client = client;
        this.redis = redis;
        this.properties = properties;
        this.json = json;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ResolvedIntent resolve(String authorization, String naturalQuery) {
        return resolve(authorization, naturalQuery, List.of());
    }

    /**
     * {@inheritDoc}
     *
     * <p>多轮降级策略：当本轮追问（如「再便宜点」）离开上下文就失去了含义时，若 AI 调用失败，
     * 单轮降级返回空意图会导致追问彻底变成无效搜索。因此多轮上下文非空时，降级兜底改用
     * {@link SearchContextSlotMerger} 把上一轮已确认的价格/口味/窗口等槽位确定性继承下来，
     * 并保留历史关键词（去掉本轮明确否定的词），让关键词路仍能搜到学生原本想看的菜。</p>
     */
    @Override
    public ResolvedIntent resolve(String authorization, String naturalQuery,
                                  List<SearchContextTurn> context) {
        List<SearchContextTurn> cleanContext = SearchContextSlotMerger.sanitizeContext(context);
        if (!properties.getHybrid().isIntentEnabled()) {
            return new ResolvedIntent(SearchIntent.empty(), true, "INTENT_DISABLED");
        }
        if (naturalQuery == null || naturalQuery.isBlank()) {
            return new ResolvedIntent(SearchIntent.empty(), true, "INTENT_DISABLED");
        }
        String cacheKey = cacheKey(naturalQuery, cleanContext);
        String localRewritten = cleanContext.isEmpty()
                ? null : SearchContextSlotMerger.rewriteQuery(cleanContext, naturalQuery);
        SearchIntent cached = readCache(cacheKey);
        if (cached != null) {
            return new ResolvedIntent(cached, false, "CACHE_HIT", localRewritten);
        }
        if (authorization == null || authorization.isBlank()) {
            // 没有可用令牌时无法调用 AI 服务，直接按降级处理。
            return degradedResult(cleanContext, naturalQuery, localRewritten, "INTENT_CALL_FAILED");
        }
        try {
            ApiResponse<AiSearchIntentClient.IntentResponse> response = client.understand(authorization,
                    new AiSearchIntentClient.UnderstandRequest(naturalQuery, cleanContext));
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null || response.getData().intent() == null) {
                log.warn("查询理解未返回有效意图，按降级处理");
                return degradedResult(cleanContext, naturalQuery, localRewritten, "INTENT_INVALID_RESPONSE");
            }
            // 二次校验：模型输出不可信，这里按共享词表与范围规则再收敛一次。
            SearchIntent normalized = SearchIntentNormalizer.normalize(response.getData().intent(), naturalQuery);
            // 多轮场景在搜索侧再做一次确定性槽位合并，防止滚动发布期间旧版 ai-service 未做上下文合并。
            SearchIntent intent = cleanContext.isEmpty() ? normalized
                    : SearchContextSlotMerger.merge(cleanContext, normalized, naturalQuery);
            // 滚动发布期间旧版 ai-service 可能不返回 promptVersion，按 0 记录而不判为解析失败。
            int promptVersion = response.getData().promptVersion() == null ? 0 : response.getData().promptVersion();
            writeCache(cacheKey, intent, promptVersion);
            String rewritten = response.getData().rewrittenQuery() != null
                    && !response.getData().rewrittenQuery().isBlank()
                    ? response.getData().rewrittenQuery() : localRewritten;
            return new ResolvedIntent(intent, false, "CACHE_MISS", rewritten);
        } catch (RuntimeException exception) {
            // AI 服务超时或不可用：按降级处理，调用方继续用关键词检索。
            log.warn("查询理解调用失败，按降级处理，exceptionType={}",
                    exception.getClass().getSimpleName());
            return degradedResult(cleanContext, naturalQuery, localRewritten, "INTENT_CALL_FAILED");
        }
    }

    /**
     * 构造降级结果：单轮为空意图；多轮继承历史已确认槽位并保留本轮显式数值条件（若有）。
     */
    private ResolvedIntent degradedResult(List<SearchContextTurn> cleanContext, String naturalQuery,
                                          String rewrittenQuery, String reason) {
        if (cleanContext.isEmpty()) {
            return new ResolvedIntent(SearchIntent.empty(), true, reason);
        }
        SearchIntent fallback = SearchContextSlotMerger.merge(cleanContext, SearchIntent.empty(), naturalQuery);
        return new ResolvedIntent(fallback, true, reason, rewrittenQuery);
    }

    /**
     * 读取意图缓存。
     *
     * @param cacheKey 缓存键
     * @return 缓存中的意图；未命中、版本不符或内容损坏时返回 {@code null}
     */
    private SearchIntent readCache(String cacheKey) {
        try {
            String cached = redis.getValue(cacheKey);
            if (cached == null || cached.isBlank()) {
                return null;
            }
            CachedIntent value = json.readValue(cached, new TypeReference<CachedIntent>() { });
            if (value == null || value.intent() == null) {
                return null;
            }
            if (!TasteTagVocabulary.VERSION.equals(value.version())) {
                // 词表已升级：旧意图里的标签可能已经改义，直接当作未命中重新解析。
                return null;
            }
            return SearchIntentNormalizer.normalize(value.intent());
        } catch (RuntimeException exception) {
            // 缓存读取或解析失败只影响加速，不影响本次搜索。
            return null;
        }
    }

    /**
     * 写入意图缓存。
     *
     * @param cacheKey      缓存键
     * @param intent        结构化意图
     * @param promptVersion 本次生成所用的 Prompt 版本号
     */
    private void writeCache(String cacheKey, SearchIntent intent, int promptVersion) {
        try {
            String payload = json.writeValueAsString(
                    new CachedIntent(TasteTagVocabulary.VERSION, promptVersion, intent));
            redis.setValue(cacheKey, payload, Duration.ofHours(
                    Math.max(1, properties.getIntent().getCacheTtlHours())));
        } catch (RuntimeException exception) {
            // 缓存写入失败不影响本次返回。
            log.warn("写入查询理解缓存失败，exceptionType={}", exception.getClass().getSimpleName());
        }
    }

    /**
     * 计算意图缓存键。
     *
     * <p>键只由查询文本的归一化摘要构成，不含用户标识：同一句查询对所有用户得到同一个
     * 意图，缓存因此可以跨用户复用，既降低成本也避免个性化缓存带来的隐私问题。</p>
     *
     * <p>无上下文时保持原有缓存键格式不变（同一句单轮查询仍可跨用户复用缓存）；
     * 有上下文时必须把上下文摘要纳入键中，否则「15块以内」上下文下的「再来点」会和「不辣」上下文下的
     * 「再来点」串用同一份缓存意图。上下文摘要包含每轮的查询与归一化意图，同样不含用户 ID。</p>
     *
     * @param query   原始查询
     * @param context 已清洗的多轮上下文
     * @return 缓存键
     */
    private String cacheKey(String query, List<SearchContextTurn> context) {
        String base = normalizeQuery(query);
        if (context == null || context.isEmpty()) {
            return CACHE_PREFIX + sha256(base);
        }
        try {
            String fingerprint = json.writeValueAsString(context);
            return CACHE_PREFIX + sha256(base + "|ctx:" + sha256(fingerprint));
        } catch (RuntimeException exception) {
            // 上下文序列化异常时按当前查询降级为独立键，不抛异常阻断搜索。
            return CACHE_PREFIX + sha256(base + "|ctx:invalid");
        }
    }

    /**
     * 归一化查询文本：NFKC（统一全半角与兼容字符）、去首尾空白、连续空白合并为一个空格、转小写。
     *
     * <p>例如「 宫保  鸡丁 」与「宫保 鸡丁」归一化后共用一份缓存；NFKC 不做繁简转换，简繁体仍各自缓存。</p>
     *
     * @param query 原始查询
     * @return 归一化文本
     */
    private String normalizeQuery(String query) {
        String normalized = Normalizer.normalize(query, Normalizer.Form.NFKC)
                .strip()
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
        return normalized;
    }

    /**
     * 计算文本的 SHA-256 摘要。
     *
     * @param text 输入文本
     * @return 十六进制摘要
     */
    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            // SHA-256 是 JDK 必备算法，出现该异常说明运行环境异常，降级为不缓存。
            throw new IllegalStateException("当前运行环境不支持 SHA-256", exception);
        }
    }
}
