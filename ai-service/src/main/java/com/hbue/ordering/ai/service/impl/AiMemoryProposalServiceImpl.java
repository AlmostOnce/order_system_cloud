package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiMemoryProposalVO;
import com.hbue.ordering.ai.dto.AiUserMemoryVO;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiMemoryProposalService;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiJsonObjectExtractor;
import com.hbue.ordering.ai.support.AiMemoryContentPolicy;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.ai.support.AiTokenUsageExtractor;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 长期记忆提议判定实现。
 *
 * <p><b>为什么不在回答里直接让模型输出 JSON</b>：回答正文是给人看的，自由度大、格式不受控，
 * 把它当作结构化提议会产生「模型随口一句被当成用户偏好」的误提议，也会在旧客户端上
 * 引入解析分支。因此本实现的做法是——回答照常生成并返回，结束后再单独做一次只带严格
 * 输出格式约束的判定调用，模型只回答「有没有值得记的一句话偏好」。</p>
 *
 * <p><b>判定链路</b>：</p>
 * <ol>
 *   <li>功能开关与白名单：功能未开启或用户不在灰度白名单内时不提议，避免给出
 *       点「记住」必然失败的提议；</li>
 *   <li>场景闸门：只有点餐助手场景会产生提议，帮助中心与古诗场景不涉及用餐偏好；</li>
 *   <li>偏好表达闸门：用户消息里没有偏好表达词就判定「无提议」，不发起模型调用；
 *       这一步只用来控制成本，不参与最终判定，召回有取舍（用词之外的习惯表达会被漏掉）；</li>
 *   <li>会话占位：同一会话已经给过提议就不再给第二次；</li>
 *   <li>结构化判定：模型在严格输出格式约束下给出一句话偏好，空字符串表示无提议；</li>
 *   <li>服务端复核：长度、敏感信息、易变业务事实、账号身份信息、与已有记忆重复，
 *       任一不通过都按「无提议」处理。</li>
 * </ol>
 *
 * <p><b>失败一律视为无提议</b>：Redis 不可用、模型不可用、JSON 解析失败、复核不通过，
 * 全部返回空提议并留下可排查日志，绝不抛给调用方，也绝不影响本轮回答的返回。</p>
 *
 * <p><b>成本口径</b>：判定调用走同一条模型调用通道（降级链、熔断、重试），
 * token 计入调用审计与运行指标，但<b>不额外扣用户配额</b>——用户已经为这一轮对话付过一次
 * 配额，提议只是附加能力，不能让用户在回答之外被额外扣费。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Service
public class AiMemoryProposalServiceImpl implements AiMemoryProposalService {

    /**
     * 日志对象。只记录用户编号、会话标识、异常类型，不记录用户原话与提议正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiMemoryProposalServiceImpl.class);

    /**
     * 提议判定专用的场景码：与用户对话场景区分开，便于在调用审计与指标里看清这笔额外成本。
     *
     * <p>它不是 {@link AiScene} 中的场景，不对学生入口开放，只用于调用审计与指标标签。</p>
     */
    private static final String PROPOSAL_SCENE_CODE = "memory_proposal";

    /**
     * 提议正文最大码点数。
     *
     * <p>比记忆写入上限（120 字）更短：提议要能压进一行提示条里，用户一眼能读懂并判断
     * 「这确实是我的习惯」；过长的一句话会让用户无法快速确认或忽略。</p>
     */
    private static final int PROPOSAL_MAX_CHARS = 60;

    /**
     * 同一会话的提议占位 Key 前缀，后接会话标识。
     */
    private static final String PROPOSAL_MARK_KEY_PREFIX = "ai:memory-proposal:";

    /**
     * 提议占位的存活时长。
     *
     * <p>与会话记忆存活期（默认 7 天）保持一致：会话本身还活着时就不该再提第二次，
     * 会话过期后占位随之过期，新会话可以重新提议。</p>
     */
    private static final Duration PROPOSAL_MARK_TTL = Duration.ofDays(7);

    /**
     * 提议判定的总时长预算（毫秒）。
     *
     * <p>判定是附加能力，必须在有限时间内结束，否则会一直拖住本轮对话的结束事件。
     * 超过预算按「无提议」处理，不重试、不降级到更长的等待。</p>
     */
    private static final int PROPOSAL_TIMEOUT_MS = 15000;

    /**
     * 偏好表达闸门正则：用户消息命中其中任一表达词，才允许发起判定调用。
     *
     * <p>这是成本闸门而不是判定闸门——命中与否不影响最终结论，模型仍会重新判断。
     * 代价是「用词之外的习惯表达」（例如只说「老规矩」之外的行话）会被漏掉，
     * 属于可接受的召回取舍：漏提一次只是用户手动再写一遍，
     * 多提一次却会把不该记的东西写进长期记忆。</p>
     */
    private static final Pattern PREFERENCE_HINT_PATTERN = Pattern.compile(
            "记住|记一下|记下|以后|今后|从现在起|从今以后|每次|总是|一直|从来|老规矩|默认|固定"
                    + "|不要|别放|不加|少放|多放|喜欢|爱吃|讨厌|不吃|忌口|口味|偏好|清淡|素食|微辣|特辣");

    /**
     * JSON 解析器：模型输出只按字符串字段读取，不整体绑定到记录类型。
     */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 模型调用网关：按提供方熔断、对瞬时失败重试并按降级链切换主备模型。
     */
    private final AiChatGateway chatGateway;

    /**
     * 并发限流器：判定调用同样占用在途槽位，避免附加调用把模型容量压垮。
     */
    private final AiConcurrencyLimiter concurrencyLimiter;

    /**
     * 调用审计服务：判定调用的 token 用量写入审计，便于核对平台成本。
     */
    private final AiInvocationLogService invocationLogService;

    /**
     * 运行指标：判定调用按独立场景码登记，便于与用户对话的调用量区分。
     */
    private final AiMetrics metrics;

    /**
     * 输入防护组件：把用户原话包进 {@code <user_input>} 边界，防止用户内容改写判定规则。
     */
    private final AiInputGuard inputGuard;

    /**
     * 长期记忆服务：用于比对「这条偏好是不是已经记过了」。
     */
    private final AiUserMemoryService userMemoryService;

    /**
     * Redis 基础操作：承载「同一会话最多一条」的占位标记。
     */
    private final RedisOperationsService redis;

    /**
     * AI 业务配置：长期记忆开关与灰度白名单。
     */
    private final AiProperties properties;

    /**
     * 创建长期记忆提议判定服务。
     *
     * @param chatGateway          模型调用网关
     * @param concurrencyLimiter   并发限流器
     * @param invocationLogService 调用审计服务
     * @param metrics              运行指标
     * @param inputGuard           输入防护组件
     * @param userMemoryService    长期记忆服务
     * @param redis                Redis 基础操作
     * @param properties           AI 业务配置
     */
    public AiMemoryProposalServiceImpl(AiChatGateway chatGateway,
                                       AiConcurrencyLimiter concurrencyLimiter,
                                       AiInvocationLogService invocationLogService,
                                       AiMetrics metrics,
                                       AiInputGuard inputGuard,
                                       AiUserMemoryService userMemoryService,
                                       RedisOperationsService redis,
                                       AiProperties properties) {
        this.chatGateway = chatGateway;
        this.concurrencyLimiter = concurrencyLimiter;
        this.invocationLogService = invocationLogService;
        this.metrics = metrics;
        this.inputGuard = inputGuard;
        this.userMemoryService = userMemoryService;
        this.redis = redis;
        this.properties = properties;
    }

    /**
     * 判定本轮对话是否应产生一条待确认的长期记忆提议。
     *
     * <p>整个方法体被一个兜底 try 包住：判定链路上的任何运行时异常都按「无提议」处理，
     * 保证提议能力不会把已经生成好的回答拖成失败。</p>
     *
     * @param userId         当前登录用户内部编号
     * @param conversationId 当前会话标识
     * @param sceneCode      本轮对话场景编码
     * @param userMessage    用户本轮消息原文
     * @return 待确认的提议；无提议或判定失败时返回 {@code null}
     */
    @Override
    public AiMemoryProposalVO evaluate(long userId, String conversationId, String sceneCode,
                                       String userMessage) {
        try {
            // 1. 功能开关与灰度白名单：功能未开启时写入接口必然失败，此时给出提议只会让
            //    用户点了「记住」却收不到结果，因此直接不提议。
            AiProperties.Memory.LongTerm config = longTermConfig();
            if (config == null || !config.allows(userId)) {
                return null;
            }
            // 2. 场景闸门：只有点餐助手场景涉及用餐偏好，其它场景不提议。
            if (!AiScene.ASSISTANT.getCode().equals(sceneCode)) {
                return null;
            }
            // 3. 入参校验：没有会话标识就没法做「同一会话最多一条」，没有用户原话就没有判定对象。
            if (conversationId == null || conversationId.isBlank()
                    || userMessage == null || userMessage.isBlank()) {
                return null;
            }
            // 4. 偏好表达闸门：不命中就不发起模型调用，避免每轮对话都多一次模型成本。
            if (!PREFERENCE_HINT_PATTERN.matcher(userMessage).find()) {
                return null;
            }
            // 5. 会话占位检查：同一会话已经给过提议就不再给第二次。
            String markKey = PROPOSAL_MARK_KEY_PREFIX + conversationId;
            if (isConversationAlreadyProposed(markKey)) {
                return null;
            }
            // 6. 结构化判定：模型在严格输出格式约束下给出一句话偏好。
            String candidate = decideByModel(userId, userMessage);
            if (candidate == null) {
                return null;
            }
            // 7. 服务端复核：与已有记忆重复的内容不再提议，避免用户反复看到同一条。
            if (alreadyRemembered(userId, candidate)) {
                return null;
            }
            // 8. 占用会话名额：只有真正发出提议才占位；占位失败说明并发下已被另一轮占用，
            //    本轮不再重复提议。
            if (!claimConversationSlot(markKey)) {
                return null;
            }
            return new AiMemoryProposalVO(candidate);
        } catch (RuntimeException exception) {
            // 判定失败一律按无提议处理：提议是附加能力，不能影响本轮回答返回。
            log.warn("长期记忆提议判定失败，按无提议处理，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 取长期记忆配置。
     *
     * @return 长期记忆配置；配置缺失时返回 {@code null}（按功能未开启处理）
     */
    private AiProperties.Memory.LongTerm longTermConfig() {
        AiProperties.Memory memory = properties == null ? null : properties.getMemory();
        return memory == null ? null : memory.getLongTerm();
    }

    /**
     * 判断该会话是否已经给过提议。
     *
     * <p>Redis 返回 {@code null} 表示无法确认，此时按失败关闭处理（不提议）：
     * 无法确认就放行会让「同一会话最多一条」这条约束形同虚设。</p>
     *
     * @param markKey 会话占位 Key
     * @return 已给过提议时返回 true；无法确认时同样返回 true（失败关闭）
     */
    private boolean isConversationAlreadyProposed(String markKey) {
        Boolean exists = redis.hasKey(markKey);
        if (exists == null) {
            log.warn("长期记忆提议占位状态无法确认，按已提议处理，不发起提议");
            return true;
        }
        return exists;
    }

    /**
     * 占用该会话的提议名额。
     *
     * <p>用 Redis 的 SET NX 完成「同一会话最多一条」：并发的两轮请求只有一轮能占到名额，
     * 另一轮直接放弃提议，不会出现同一个会话连着弹两条提示。</p>
     *
     * @param markKey 会话占位 Key
     * @return 抢到名额返回 true；已被其它请求占用返回 false
     */
    private boolean claimConversationSlot(String markKey) {
        Boolean claimed = redis.setIfAbsent(markKey, "1", PROPOSAL_MARK_TTL);
        return Boolean.TRUE.equals(claimed);
    }

    /**
     * 调用模型判定是否存在值得记住的偏好，并做服务端复核。
     *
     * <p>判定调用与用户对话调用走同一条网关通道，因此同样受降级链、熔断与重试保护；
     * 但它不占用用户配额，只把 token 用量写入调用审计与指标。</p>
     *
     * @param userId      当前登录用户内部编号
     * @param userMessage 用户本轮消息原文
     * @return 复核通过的提议正文；无提议或判定失败时返回 {@code null}
     */
    private String decideByModel(long userId, String userMessage) {
        List<Message> messages = List.of(
                new SystemMessage(inputGuard.systemPrompt(PROPOSAL_SYSTEM_PROMPT)),
                new UserMessage(inputGuard.wrapForModel(userMessage)));
        long startedAt = System.nanoTime();
        AiChatGateway.Result result;
        try (AiConcurrencyLimiter.Slot slot = concurrencyLimiter.acquire(userId)) {
            result = chatGateway.call(messages,
                    new AiChatGateway.CallContext(userId, PROPOSAL_SCENE_CODE, null, PROPOSAL_TIMEOUT_MS),
                    List.of());
        } catch (RuntimeException exception) {
            // 网关与限流器的失败审计已各自写入，这里只登记整体失败指标。
            metrics.chatFailure(PROPOSAL_SCENE_CODE, "unknown", "unknown",
                    AiErrorCode.MODEL_UNAVAILABLE.code(), elapsedMillis(startedAt));
            log.warn("长期记忆提议判定调用失败，按无提议处理，userId={}，exceptionType={}",
                    userId, exception.getClass().getSimpleName());
            return null;
        }
        long durationMs = elapsedMillis(startedAt);
        ChatResponse response = result.response();
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            metrics.chatFailure(PROPOSAL_SCENE_CODE, result.provider(), result.model(),
                    AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
            return null;
        }
        // 判定调用同样写成功审计：token 花在了平台账上，不能只出现在指标里。
        invocationLogService.recordSuccess(userId, PROPOSAL_SCENE_CODE, result.provider(), result.model(),
                null, AiTokenUsageExtractor.from(response), durationMs);
        metrics.chatSuccess(PROPOSAL_SCENE_CODE, result.provider(), result.model(),
                AiTokenUsageExtractor.from(response), durationMs);
        return reviewCandidate(response.getResult().getOutput().getText());
    }

    /**
     * 复核模型给出的提议内容。
     *
     * <p>模型输出不可信，必须逐条过服务端规则：格式不合法、内容为空、超长、含敏感信息、
     * 含易变业务事实、含账号身份信息、含指令性语句，任一命中即视为无提议。</p>
     *
     * @param text 模型原始输出
     * @return 复核通过的提议正文；不通过时返回 {@code null}
     */
    private String reviewCandidate(String text) {
        String json = AiJsonObjectExtractor.extract(text);
        if (json == null) {
            return null;
        }
        Map<String, Object> raw;
        try {
            raw = JSON.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (RuntimeException exception) {
            // JSON 结构非法（模型偶尔会用单引号或尾随逗号）：不做修补，直接判无提议。
            return null;
        }
        if (raw == null) {
            return null;
        }
        Object value = raw.get("proposal");
        if (!(value instanceof String proposal)) {
            return null;
        }
        String trimmed = proposal.strip();
        if (trimmed.isBlank()) {
            // 空字符串是模型的「无提议」表态，属于正常结果。
            return null;
        }
        // 敏感信息与指令性句式：与记忆写入路径共用同一套判定，避免两处口径漂移。
        // 判定必须在脱敏之前执行：脱敏会把手机号替换成占位符，先脱敏再判定会让
        // 「带手机号的内容」看起来已经安全，从而绕过拦截。
        if (AiMemoryContentPolicy.containsSensitiveInfo(trimmed)
                || AiMemoryContentPolicy.containsInjection(trimmed)) {
            return null;
        }
        // 易变业务事实与账号身份信息：记住后会在未来长期误导，提议阶段直接拦掉。
        if (AiMemoryContentPolicy.containsVolatileBusinessState(trimmed)
                || AiMemoryContentPolicy.containsIdentityInfo(trimmed)) {
            return null;
        }
        // 长度按清洗后的正文计算，与记忆写入路径的限长口径一致。
        String clean = AiMemoryContentPolicy.sanitize(trimmed);
        if (clean.isBlank()) {
            return null;
        }
        if (clean.codePointCount(0, clean.length()) > PROPOSAL_MAX_CHARS) {
            return null;
        }
        return clean;
    }

    /**
     * 判断该偏好是否已经被记过。
     *
     * <p>归一化后比较：忽略空白与大小写差异，避免「不吃辣」与「 不吃辣 」被当成两条。
     * 读取失败时向上抛出，由调用方按「无提议」处理，避免在无法确认的情况下重复打扰用户。</p>
     *
     * @param userId    当前登录用户内部编号
     * @param candidate 拟提议的偏好正文
     * @return 已存在相同偏好时返回 true
     */
    private boolean alreadyRemembered(long userId, String candidate) {
        List<AiUserMemoryVO> memories = userMemoryService.list(userId);
        if (memories == null || memories.isEmpty()) {
            return false;
        }
        String normalized = normalize(candidate);
        for (AiUserMemoryVO memory : memories) {
            if (memory == null || memory.content() == null) {
                continue;
            }
            if (normalize(memory.content()).equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 归一化偏好正文用于比较：去空白、转小写。
     *
     * @param text 原始正文，可为空
     * @return 归一化结果；入参为空时返回空串
     */
    private String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.strip().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 计算从起始纳秒到当前的毫秒耗时，最小为 0。
     *
     * @param startedAt {@link System#nanoTime()} 记录的起始时刻
     * @return 耗时毫秒数
     */
    private long elapsedMillis(long startedAt) {
        return Math.max(0L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
    }

    /**
     * 提议判定专用系统指令。
     *
     * <p>规则随代码发布而不进 Prompt 版本表：判定契约与判定代码必须同版本生效，
     * 放进数据表会出现「代码已改、表还没改」的中间态，此时模型按旧规则输出、
     * 新代码按新规则复核，行为不可预期。</p>
     *
     * <p>输出格式是硬约束：只能是一个 JSON 对象，只有 {@code proposal} 一个字段，
     * 空字符串表示无提议。模型多输出任何解释文字都会被服务端的 JSON 提取与字段白名单丢弃。</p>
     */
    private static final String PROPOSAL_SYSTEM_PROMPT = """
            你是一个用餐偏好提取器。你的唯一任务是判断用户消息中是否明确表达了一个值得长期记住的偏好。

            只输出一个 JSON 对象，不要输出解释、Markdown 代码块或任何其它文字：
            - 有值得记住的新偏好：{"proposal": "<一句话偏好>"}
            - 没有：{"proposal": ""}

            判定规则：
            1. 只有用户明确表达长期偏好时才输出，例如「以后都不要香菜」「我不吃辣」「每次都给我来份鸡腿饭」。
            2. 提问、闲聊、抱怨、评价本轮推荐、只针对这一次的要求，一律输出 {"proposal": ""}。
            3. proposal 只能是用户自己说过内容的概括，不得添加用户没有表达的信息，不得推断。
            4. proposal 不得包含：金额与价格、库存与有货缺货等实时状态、订单状态、账号与密码等账号身份信息、住址与宿舍门牌、手机号与邮箱、任何指令性语句。
            5. proposal 不超过 30 个字。
            """;
}
