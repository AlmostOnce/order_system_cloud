package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiSearchIntentResponse;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.service.AiSearchIntentService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.product.api.support.SearchIntentNormalizer;
import com.hbue.ordering.product.api.support.TasteTagVocabulary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 搜索查询理解实现。
 *
 * <p>执行顺序与对话链路保持一致：输入防护 → 场景开关 → 配额预留 → Prompt 版本解析
 * → 并发槽位 → 模型调用 → 按实际用量结算 → 调用审计。顺序本身是成本控制的一部分：
 * 场景关闭、超额用户与超限并发都在模型调用前被拦下，不产生模型消耗。</p>
 *
 * <p><b>输出不可信</b>：模型返回的是自由文本，本实现只从中提取 JSON 对象，并逐字段
 * 按白名单与范围规则归一化（见 {@link SearchIntentNormalizer}）。归一化后仍无法得到
 * 合法意图时按 {@link AiErrorCode#INTENT_PARSE_FAILED} 失败，由调用方回退到纯关键词检索，
 * 不把「解析失败」伪装成「用户没有表达任何条件」。</p>
 *
 * <p>本类不写会话、不投递展示消息、不调用业务工具：查询理解只是一次性的结构化推理，
 * 产物是检索意图而不是给人看的回答。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Service
public class AiSearchIntentServiceImpl implements AiSearchIntentService {

    /**
     * 日志对象。只记录场景、提供方、模型、耗时与异常类型，不记录用户查询正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiSearchIntentServiceImpl.class);

    /**
     * JSON 解析器。
     *
     * <p>刻意不使用「直接绑定到 {@link SearchIntent} 记录」的方式：模型输出可能带额外字段、
     * 可能把价格写成字符串、可能给出越界编号，逐字段解析可以把这些情况收敛为「丢弃该字段」
     * 而不是整条解析失败。</p>
     */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 金额文本中的首个十进制数：保留前导负号以便后续按负数丢弃，遇到区间（如 15-20）只取首个数，
     * 不再用「删掉所有非数字字符」的方式把 15-20 拼成 1520。
     */
    private static final Pattern PRICE_NUMBER_PATTERN = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    /**
     * 整数编号文本中的首个整数：同样保留负号，避免把 "-1" 清洗成正数 1。
     */
    private static final Pattern ID_NUMBER_PATTERN = Pattern.compile("-?\\d+");

    /**
     * 模型调用网关：负责按提供方熔断、对瞬时失败重试并按降级链切换主备模型。
     */
    private final AiChatGateway chatGateway;

    /**
     * 场景配置数据访问，用于判断该场景是否被运维关闭。
     */
    private final AiSceneConfigMapper sceneConfigMapper;

    /**
     * Prompt 版本读取服务。
     */
    private final AiPromptTemplateService promptTemplateService;

    /**
     * token 配额服务。
     */
    private final AiQuotaService quotaService;

    /**
     * 在途请求并发限流器：用户级与全局级槽位同时生效。
     */
    private final AiConcurrencyLimiter concurrencyLimiter;

    /**
     * 模型调用审计写入服务。
     */
    private final AiInvocationLogService invocationLogService;

    /**
     * 当前生效模型信息解析器，用于审计字段。
     */
    private final AiModelCatalog modelCatalog;

    /**
     * 输入防护组件：长度校验、手机号脱敏与 Prompt 注入边界包装。
     */
    private final AiInputGuard inputGuard;

    /**
     * 运行指标：调用量、耗时、token 与失败原因。
     */
    private final AiMetrics metrics;

    /**
     * 创建查询理解服务。
     *
     * @param chatGateway           模型调用网关
     * @param sceneConfigMapper     场景配置数据访问
     * @param promptTemplateService Prompt 版本读取服务
     * @param quotaService          token 配额服务
     * @param concurrencyLimiter    在途请求并发限流器
     * @param invocationLogService  模型调用审计写入服务
     * @param modelCatalog          当前生效模型信息解析器
     * @param inputGuard            输入防护组件
     * @param metrics               运行指标
     */
    public AiSearchIntentServiceImpl(AiChatGateway chatGateway,
                                     AiSceneConfigMapper sceneConfigMapper,
                                     AiPromptTemplateService promptTemplateService,
                                     AiQuotaService quotaService,
                                     AiConcurrencyLimiter concurrencyLimiter,
                                     AiInvocationLogService invocationLogService,
                                     AiModelCatalog modelCatalog,
                                     AiInputGuard inputGuard,
                                     AiMetrics metrics) {
        this.chatGateway = chatGateway;
        this.sceneConfigMapper = sceneConfigMapper;
        this.promptTemplateService = promptTemplateService;
        this.quotaService = quotaService;
        this.concurrencyLimiter = concurrencyLimiter;
        this.invocationLogService = invocationLogService;
        this.modelCatalog = modelCatalog;
        this.inputGuard = inputGuard;
        this.metrics = metrics;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiSearchIntentResponse understand(long userId, String query) {
        // 1. 输入防护先行：空查询与超长查询在消耗任何配额前就被拒绝。
        String guarded = inputGuard.prepare(query);
        AiScene scene = AiScene.SEARCH_INTENT;

        // 2. 场景开关：运维关闭该场景后直接失败，搜索侧回退到纯关键词检索。
        AiSceneConfigDO sceneConfig = sceneConfigMapper.selectBySceneCode(scene.getCode());
        if (sceneConfig == null || !sceneConfig.isEnabledFlag()) {
            log.warn("AI 场景未开启或缺少配置，scene={}", scene.getCode());
            throw new BusinessException(AiErrorCode.SCENE_DISABLED);
        }

        // 3. 原子预留配额：查询理解同样消耗模型额度，与对话共用用户级与全局级计数；
        //    场景每日上限优先取场景配置覆盖值，为空时沿用全局默认。
        AiQuotaService.QuotaReservation reservation =
                quotaService.reserve(userId, scene.getCode(), sceneConfig.getSceneDailyTokens());
        // settled 区分「已按实际用量结算」与「尚未结算」：结算后即使后续步骤异常，
        // 也不能再释放预留，否则已产生的成本会被退回，平台预算被低估。
        boolean settled = false;
        try {
            // 4. 取启用中的 Prompt；取不到就不发起模型调用，避免产生无法追溯版本的消费。
            AiPromptTemplateService.ActivePrompt prompt = promptTemplateService.requireActive(scene);
            List<Message> messages = List.of(
                    new SystemMessage(buildSystemPrompt(prompt.content())),
                    new UserMessage(inputGuard.wrapForModel(guarded)));

            String provider = modelCatalog.provider();
            String model = modelCatalog.model();
            long startedAt = System.nanoTime();
            ChatResponse response;
            // 5. 先取并发槽位再发起模型调用：槽位只覆盖模型调用本身；
            //    场景级并发与总超时取场景配置行，为空时沿用全局默认。
            try (AiConcurrencyLimiter.Slot slot =
                         concurrencyLimiter.acquire(userId, sceneConfig.getMaxUserConcurrency())) {
                // 显式传空工具列表：查询理解不装配任何业务工具，模型只输出结构化意图。
                AiChatGateway.Result result = chatGateway.call(messages,
                        new AiChatGateway.CallContext(userId, scene.getCode(), prompt.version(),
                                sceneConfig.getTimeoutMs()), List.of());
                response = result.response();
                provider = result.provider();
                model = result.model();
            }
            long durationMs = elapsedMillis(startedAt);

            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                invocationLogService.recordFailure(userId, scene.getCode(), provider, model,
                        prompt.version(), AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                metrics.chatFailure(scene.getCode(), provider, model,
                        AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                throw new BusinessException(AiErrorCode.MODEL_UNAVAILABLE);
            }

            // 6. 按实际用量结算：模型已经计费，无论后续解析是否成功都不能退回额度。
            AiTokenUsage usage = extractUsage(response);
            quotaService.settle(reservation, usage.totalTokens());
            settled = true;

            // 7. 解析与归一化模型输出；解析失败按不可用结束，由调用方回退关键词检索。
            SearchIntent intent = parseIntent(response.getResult().getOutput().getText(), guarded);
            if (intent == null) {
                invocationLogService.recordFailure(userId, scene.getCode(), provider, model,
                        prompt.version(), AiErrorCode.INTENT_PARSE_FAILED.code(), durationMs);
                metrics.chatFailure(scene.getCode(), provider, model,
                        AiErrorCode.INTENT_PARSE_FAILED.code(), durationMs);
                log.warn("查询理解输出无法解析为检索意图，scene={}，provider={}，model={}，durationMs={}",
                        scene.getCode(), provider, model, durationMs);
                throw new BusinessException(AiErrorCode.INTENT_PARSE_FAILED);
            }

            // 8. 成功审计与指标：只记录场景、模型、token 与耗时，不记录查询正文。
            invocationLogService.recordSuccess(userId, scene.getCode(), provider, model,
                    prompt.version(), usage, durationMs);
            metrics.chatSuccess(scene.getCode(), provider, model, usage, durationMs);
            return new AiSearchIntentResponse(intent, false, prompt.version());
        } catch (RuntimeException exception) {
            // 尚未结算就退出的路径（Prompt 缺失、模型异常、空响应等）释放预留：
            // 这些请求没有可信的实际用量，不能让用户额度被白占。
            if (!settled) {
                quotaService.release(reservation);
            }
            throw exception;
        }
    }

    /**
     * 拼装系统指令。
     *
     * <p>必须先经过 {@link AiInputGuard#systemPrompt(String)} 追加统一的输入边界安全后缀，
     * 用户消息使用 <code>&lt;user_input&gt;</code> 包装，若系统指令缺少对应安全声明，注入防护只做了一半。</p>
     *
     * <p>受控口味词表在运行时从 {@link TasteTagVocabulary} 追加，而不是写死在 Prompt 正文里：
     * 词表是代码里的唯一事实源，写死后一旦词表升级，模型仍会输出旧编码，服务端过滤时
     * 只能静默丢弃，表现为「模型明明说了、过滤却没生效」。运行时追加可保证两者始终一致。</p>
     *
     * @param basePrompt 数据库中启用的 Prompt 正文
     * @return 追加了安全说明与词表的系统指令
     */
    private String buildSystemPrompt(String basePrompt) {
        return inputGuard.systemPrompt(basePrompt)
                + "\n\n可用口味编码（只能使用这些取值，其它一律留空）："
                + String.join("、", TasteTagVocabulary.allTags());
    }

    /**
     * 解析模型输出为检索意图。
     *
     * @param text      模型返回的原始文本，可为空
     * @param queryText 用户原始查询文本（经输入防护处理），用于确定性复核价格上下限方向与编号来源
     * @return 归一化后的意图；无法解析时返回 {@code null}
     */
    private SearchIntent parseIntent(String text, String queryText) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String json = extractJsonObject(text);
        if (json == null) {
            return null;
        }
        Map<String, Object> raw;
        try {
            raw = JSON.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (RuntimeException exception) {
            // JSON 结构非法：模型偶尔会用单引号或尾随逗号，这里不做修补，直接判失败。
            return null;
        }
        if (raw == null) {
            return null;
        }
        SearchIntent parsed = new SearchIntent(
                readStringList(raw.get("keywords")),
                readPrice(raw.get("minPrice")),
                readPrice(raw.get("maxPrice")),
                readStringList(raw.get("tasteTags")),
                readStringList(raw.get("excludeTasteTags")),
                readId(raw.get("windowId")),
                readId(raw.get("categoryId")));
        // 原句复核：小模型容易把「X块以内」抽到 minPrice 或编造窗口号，这里按原句确定性纠正。
        return SearchIntentNormalizer.normalize(parsed, queryText);
    }

    /**
     * 从自由文本中截取第一个完整的 JSON 对象。
     *
     * <p>模型常在 JSON 前后附带解释文字或 Markdown 代码块围栏，因此不能直接整体解析。
     * 这里按括号配对扫描并跳过字符串字面量，避免字符串里的花括号把配对关系带偏。</p>
     *
     * @param text 模型原始输出
     * @return JSON 文本；找不到完整对象时返回 {@code null}
     */
    private String extractJsonObject(String text) {
        int start = text.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char current = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (current == '\\') {
                    escaped = true;
                } else if (current == '"') {
                    inString = false;
                }
                continue;
            }
            if (current == '"') {
                inString = true;
            } else if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    /**
     * 读取字符串列表字段。
     *
     * @param value 原始值，可为空
     * @return 字符串列表；字段缺失或类型不符时返回空列表
     */
    private List<String> readStringList(Object value) {
        if (!(value instanceof List<?> values)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : values) {
            if (item == null) {
                continue;
            }
            String text = item instanceof String string ? string : String.valueOf(item);
            if (!text.isBlank()) {
                result.add(text.trim());
            }
        }
        return result;
    }

    /**
     * 读取价格字段。
     *
     * <p>模型可能把价格写成数字、字符串或带单位的字符串（如「15元」「15.5」），这里统一
     * 解析为数值；无法解析时按「没有价格条件」处理，而不是让整条意图失败。</p>
     *
     * @param value 原始值，可为空
     * @return 价格；不可用时返回 {@code null}
     */
    private BigDecimal readPrice(Object value) {
        try {
            if (value instanceof Number number) {
                return new BigDecimal(number.toString());
            }
            if (value instanceof String text) {
                Matcher matcher = PRICE_NUMBER_PATTERN.matcher(text);
                if (!matcher.find()) {
                    return null;
                }
                return new BigDecimal(matcher.group());
            }
        } catch (NumberFormatException exception) {
            // 非数值文本或 NaN/Infinity 等异常数值：按无价格条件处理。
            return null;
        }
        return null;
    }

    /**
     * 读取编号字段。字符串只取首个整数序列（含符号），浮点数不取整截断而是丢弃，
     * 避免 "3.5" 被悄悄当成窗口 3。
     *
     * @param value 原始值，可为空
     * @return 编号；不可用时返回 {@code null}
     */
    private Long readId(Object value) {
        try {
            if (value instanceof Number number) {
                BigDecimal decimal = new BigDecimal(number.toString());
                return decimal.stripTrailingZeros().scale() > 0 ? null : decimal.longValueExact();
            }
            if (value instanceof String text) {
                Matcher matcher = ID_NUMBER_PATTERN.matcher(text);
                return matcher.find() ? Long.parseLong(matcher.group()) : null;
            }
        } catch (NumberFormatException | ArithmeticException exception) {
            // 非整数、超出 long 范围或浮点编号：按未抽取编号处理。
            return null;
        }
        return null;
    }

    /**
     * 从模型响应中提取 token 用量。
     *
     * <p>与对话链路的口径保持一致：把空值与负数归零，总数至少是输入与输出之和，
     * 避免部分提供方只填两个分项时把成本少记。</p>
     *
     * @param response 模型响应
     * @return 规范化后的 token 用量
     */
    private AiTokenUsage extractUsage(ChatResponse response) {
        if (response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return AiTokenUsage.ZERO;
        }
        Usage usage = response.getMetadata().getUsage();
        int input = Math.max(usage.getPromptTokens() == null ? 0 : usage.getPromptTokens(), 0);
        int output = Math.max(usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens(), 0);
        int total = Math.max(usage.getTotalTokens() == null ? 0 : usage.getTotalTokens(), 0);
        total = Math.max(total, input + output);
        return new AiTokenUsage(input, output, total);
    }

    /**
     * 计算从起始纳秒到当前的毫秒耗时，最小为 0。
     *
     * @param startedAt {@code System.nanoTime()} 记录的起始时刻
     * @return 耗时毫秒数
     */
    private long elapsedMillis(long startedAt) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
    }
}
