package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;
import com.hbue.ordering.ai.dto.AiMemoryProposalVO;
import com.hbue.ordering.ai.dto.AiMemoryMessage;
import com.hbue.ordering.ai.dto.AiMessageOutboxCommand;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.service.AiChatGateway;
import com.hbue.ordering.ai.service.AiChatService;
import com.hbue.ordering.ai.service.AiConcurrencyLimiter;
import com.hbue.ordering.ai.service.AiConversationMemory;
import com.hbue.ordering.ai.service.AiInputGuard;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.ai.service.AiMemoryProposalService;
import com.hbue.ordering.ai.service.AiMessageOutboxService;
import com.hbue.ordering.ai.service.AiModelCatalog;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.service.AiQuotaService;
import com.hbue.ordering.ai.service.AiToolProvider;
import com.hbue.ordering.ai.service.AiMenuCardResolver;
import com.hbue.ordering.ai.service.AiKnowledgeSearchService;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.ai.service.AiUserProfileService;
import com.hbue.ordering.common.core.ticket.TicketTextSanitizer;
import com.hbue.ordering.ai.support.AiKnowledgeReferences;
import com.hbue.ordering.ai.support.AiPoetryKnowledge;
import com.hbue.ordering.ai.support.AiReplyCards;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiMetrics;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.ai.support.AiTokenUsageExtractor;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 助手对话链路实现。
 *
 * <p>执行顺序固定为：输入防护 → 场景开关 → 配额原子预留 → Prompt 版本解析 → 会话打开
 * → 历史装载 → 并发槽位 → 模型调用 → 按实际用量结算预留 → 会话回写 → 展示投递入队
 * → 调用审计与指标。顺序本身是成本、并发与安全控制的一部分：在调用模型前拦截非法输入、
 * 关闭的场景、超额用户与超限并发，不消耗模型额度；Prompt 在调用前解析，取不到版本
 * 就不发起调用，因此审计行里不会出现「没有版本的模糊回答」。</p>
 *
 * <p>会话部分遵循两条边界：</p>
 *
 * <ul>
 *   <li><b>模型上下文不是业务事实</b>：历史只用于延续对话，其中的价格、库存等文字
 *       一律不作为事实来源，事实仍由业务服务提供；</li>
 *   <li><b>记忆不阻断主链路</b>：会话存储不可用时按「无上下文」继续回答，只有会话
 *       归属校验失败才拒绝（越权不能降级）。</li>
 * </ul>
 *
 * <p>本类不执行任何有副作用的写操作，也不调用业务写接口。只读工具由
 * {@link AiToolProvider} 按当前用户与原始访问令牌装配：令牌只透传给下游服务，工具
 * 在每个请求内独立创建；工具执行失败不中断对话，模型只会收到工具的错误结果。
 * 工具调用轨迹不进入会话上下文，会话历史仍只保存用户消息与最终回答。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiChatServiceImpl implements AiChatService {

    /**
     * 日志对象。只记录场景、模型、token、耗时与异常类型，不记录用户输入或回答正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiChatServiceImpl.class);

    /**
     * 可选检索场景单个分类的召回条数，与知识库默认 top-k 保持一致。
     *
     * <p>古诗场景要同时覆盖诗词与诗人小传两个分类，而检索接口按单一分类过滤，
     * 因此按分类分别召回后合并；合并结果再按该上限截断，避免参考片段翻倍推高 token 成本。</p>
     */
    private static final int OPTIONAL_KNOWLEDGE_TOP_K = 5;

    /**
     * 模型调用网关：按提供方熔断、对瞬时失败重试，并按降级链切换主备模型。
     */
    private final AiChatGateway chatGateway;

    /**
     * 场景配置数据访问。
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
     * 运行指标：调用量、耗时、token、失败原因。
     */
    private final AiMetrics metrics;

    /**
     * 输入防护组件。
     */
    private final AiInputGuard inputGuard;

    /**
     * 模型调用审计服务。
     */
    private final AiInvocationLogService invocationLogService;

    /**
     * 当前生效模型信息解析器，用于审计字段。
     */
    private final AiModelCatalog modelCatalog;

    /**
     * 会话记忆端口，提供会话打开、历史装载与本轮回写。
     */
    private final AiConversationMemory conversationMemory;

    /**
     * 展示消息投递任务服务，把本轮对话异步送到通知服务落库。
     */
    private final AiMessageOutboxService outboxService;

    /**
     * 只读业务工具装配器，按当前用户与访问令牌构造本轮可用的工具回调。
     */
    private final AiToolProvider toolProvider;

    /** 回答完成后核实卡片的当前价格与可售状态。 */
    private final AiMenuCardResolver cardResolver;

    /** 帮助中心在调用模型前强制检索的知识服务。 */
    private final AiKnowledgeSearchService knowledgeSearch;

    /** L2 用户画像摘要服务：按当前登录用户从真实订单派生，过期或异常时返回空串降级。 */
    private final AiUserProfileService userProfileService;

    /** L3 长期偏好记忆服务：只注入助手场景，召回失败静默返回空列表，不阻断对话。 */
    private final AiUserMemoryService userMemoryService;

    /**
     * 长期记忆提议判定服务：回答生成后判断是否该向用户提议一条待确认的长期偏好。
     *
     * <p>失败一律按「无提议」降级，绝不影响本轮回答的返回。</p>
     */
    private final AiMemoryProposalService memoryProposalService;

    /** 长期记忆单条入模正文上限（UTF-16 码元），与写入上限 120 字保持一致。 */
    private static final int MEMORY_LINE_MAX_CHARS = 120;

    /** 长期记忆单轮最多入模条数，与召回 topK 上限 3 保持一致。 */
    private static final int MEMORY_MAX_ITEMS = 3;

    /**
     * 创建助手对话服务。
     *
     * @param chatGateway            模型调用网关（降级链、重试与熔断）
     * @param sceneConfigMapper      场景配置数据访问
     * @param promptTemplateService  Prompt 版本读取服务
     * @param quotaService           token 配额服务
     * @param concurrencyLimiter     在途请求并发限流器
     * @param metrics                运行指标
     * @param inputGuard             输入防护组件
     * @param invocationLogService   模型调用审计服务
     * @param modelCatalog           当前生效模型信息解析器
     * @param conversationMemory     会话记忆端口
     * @param outboxService          展示消息投递任务服务
     * @param toolProvider           只读业务工具装配器
     * @param cardResolver           菜品实时回查器
     * @param knowledgeSearch        知识库检索服务
     * @param userProfileService     用户画像摘要服务（仅助手场景消费）
     * @param userMemoryService      长期偏好记忆服务（仅助手场景消费，失败静默降级）
     * @param memoryProposalService  长期记忆提议判定服务（失败静默降级为无提议）
     */
    public AiChatServiceImpl(AiChatGateway chatGateway,
                             AiSceneConfigMapper sceneConfigMapper,
                             AiPromptTemplateService promptTemplateService,
                             AiQuotaService quotaService,
                             AiConcurrencyLimiter concurrencyLimiter,
                             AiMetrics metrics,
                             AiInputGuard inputGuard,
                             AiInvocationLogService invocationLogService,
                             AiModelCatalog modelCatalog,
                             AiConversationMemory conversationMemory,
                             AiMessageOutboxService outboxService,
                             AiToolProvider toolProvider, AiMenuCardResolver cardResolver,
                             AiKnowledgeSearchService knowledgeSearch,
                             AiUserProfileService userProfileService,
                             AiUserMemoryService userMemoryService,
                             AiMemoryProposalService memoryProposalService) {
        this.chatGateway = chatGateway;
        this.sceneConfigMapper = sceneConfigMapper;
        this.promptTemplateService = promptTemplateService;
        this.quotaService = quotaService;
        this.concurrencyLimiter = concurrencyLimiter;
        this.metrics = metrics;
        this.inputGuard = inputGuard;
        this.invocationLogService = invocationLogService;
        this.modelCatalog = modelCatalog;
        this.conversationMemory = conversationMemory;
        this.outboxService = outboxService;
        this.toolProvider = toolProvider;
        this.cardResolver = cardResolver;
        this.knowledgeSearch = knowledgeSearch;
        this.userProfileService = userProfileService;
        this.userMemoryService = userMemoryService;
        this.memoryProposalService = memoryProposalService;
    }

    /**
     * 执行一次助手对话（不提供依赖用户身份的工具）。
     *
     * @param userId                从已验证 JWT 解析出的内部用户编号
     * @param message               用户消息原文
     * @param requestedConversationId 客户端携带的对话标识，可为空
     * @param sceneCode             场景编码，可为空；为空按 assistant 处理
     * @return 模型回答与调用元数据
     */
    @Override
    public AiChatResponse chat(long userId, String message, String requestedConversationId,
                               String sceneCode) {
        return chat(userId, message, requestedConversationId, sceneCode, null);
    }

    /**
     * 执行一次助手对话，可携带当前用户的访问令牌以启用只读业务工具。
     *
     * @param userId                从已验证 JWT 解析出的内部用户编号
     * @param message               用户消息原文
     * @param requestedConversationId 客户端携带的对话标识，可为空
     * @param sceneCode             场景编码，可为空；为空按 assistant 处理
     * @param authorization         当前请求的 Authorization 头原文，可为空；为空不提供工具
     * @return 模型回答与调用元数据
     * @throws BusinessException 输入非法、场景未知或关闭、配额不足、并发超限、Prompt 缺失、
     *                          会话不属于当前用户或模型不可用时抛出
     */
    @Override
    public AiChatResponse chat(long userId, String message, String requestedConversationId,
                               String sceneCode, String authorization) {
        return execute(userId, message, requestedConversationId, sceneCode, authorization, null);
    }

    /**
     * 流式对话共享普通对话的配额、上下文、工具和审计流程。
     * 接收器失败时异常沿调用链传播，未结算预留由统一清理逻辑释放。
     */
    @Override
    public AiChatResponse stream(long userId, String message, String conversationId, String sceneCode,
                                 String authorization, java.util.function.Consumer<String> onText) {
        return execute(userId, message, conversationId, sceneCode, authorization,
                java.util.Objects.requireNonNull(onText));
    }

    /** 根据是否提供增量接收器选择模型调用方式，其余业务规则保持一致。 */
    private AiChatResponse execute(long userId, String message, String requestedConversationId,
                                   String sceneCode, String authorization,
                                   java.util.function.Consumer<String> onText) {
        // 1. 输入防护必须在任何模型或配额操作之前，非法输入不消耗资源。
        String guardedInput = inputGuard.prepare(message);
        // 场景只决定服务端配置与配额维度，不接受客户端指定 Prompt、模型或用户身份。
        AiScene scene = resolveScene(sceneCode);

        // 2. 场景关闭时直接失败，让调用方退回非 AI 路径；不查询 Prompt、不调用模型。
        AiSceneConfigDO sceneConfig = sceneConfigMapper.selectBySceneCode(scene.getCode());
        if (sceneConfig == null || !sceneConfig.isEnabledFlag()) {
            log.warn("AI 场景未开启或缺少配置，scene={}", scene.getCode());
            throw new BusinessException(AiErrorCode.SCENE_DISABLED);
        }

        // 3. 原子预留配额：场景、用户总量与全平台三个计数一次扣减，任一项超限整体拒绝，
        //    避免并发窗口内多个请求各自通过预检后一起超额。调用结束后按实际用量校正。
        //    场景每日上限优先取场景配置覆盖值，为空时由配额服务沿用全局默认。
        AiQuotaService.QuotaReservation reservation =
                quotaService.reserve(userId, scene.getCode(), sceneConfig.getSceneDailyTokens());
        // settled 区分「已按实际用量结算」与「尚未结算」：结算后即使后续步骤异常，
        // 也不能再释放预留，否则已产生的用量会被错误退回，平台成本被低估。
        boolean settled = false;
        try {
            // 4. 取启用中的 Prompt；取不到就不发起模型调用，避免产生无法追溯版本的消费。
            AiPromptTemplateService.ActivePrompt prompt = promptTemplateService.requireActive(scene);
            // 4.1 场景策略决定调用模型前是否检索知识库：
            //     帮助中心强制检索、无依据拒答；古诗场景先检索诗词与诗人知识、未命中再按常识回答；
            //     助手场景不检索，实时数据交给只读工具。
            List<AiKnowledgeSearchHit> knowledgeHits = resolveKnowledgeHits(scene, guardedInput);
            // 业务工具只对点餐助手开放：帮助中心与古诗场景不查菜单、购物车与订单，避免无关数据入模。
            AiToolProvider.ToolBinding binding = scene.isBusinessToolsEnabled()
                    ? resolveToolBinding(userId, scene.getCode(), authorization)
                    : new AiToolProvider.ToolBinding(List.of(), new AiReplyCards());
            List<ToolCallback> toolCallbacks = binding.callbacks();
            // 画像摘要只对点餐助手注入：读取或派生失败在服务内部已降级为空串，不阻断对话。
            // 模板含 {{profile}} / {profile} 时原位字面量替换，否则作为独立段落附在系统指令末尾；
            // 无画像时同样清掉模板里的空占位符，避免 {{profile}} 字面量原样泄漏给模型。
            String profileBlock = scene == AiScene.ASSISTANT
                    ? buildProfileBlock(userProfileService.resolveProfileSummary(userId, authorization))
                    : "";
            // L3 长期偏好记忆同样只注入点餐助手场景：召回失败在服务内部静默降级为空列表，
            // 段落明确声明「历史偏好参考、当轮用户明确表达优先」，防止旧偏好压过当前指令。
            String memoryBlock = scene == AiScene.ASSISTANT
                    ? buildLongTermMemoryBlock(userMemoryService.recall(userId, guardedInput))
                    : "";
            String baseTemplate = prompt.content();
            boolean hasProfilePlaceholder =
                    baseTemplate.contains("{{profile}}") || baseTemplate.contains("{profile}");
            if (hasProfilePlaceholder) {
                baseTemplate = baseTemplate.replace("{{profile}}", profileBlock).replace("{profile}", profileBlock);
            }
            boolean hasMemoryPlaceholder =
                    baseTemplate.contains("{{memory}}") || baseTemplate.contains("{memory}");
            if (hasMemoryPlaceholder) {
                baseTemplate = baseTemplate.replace("{{memory}}", memoryBlock).replace("{memory}", memoryBlock);
            }
            String systemPrompt = inputGuard.systemPrompt(baseTemplate);
            if (!toolCallbacks.isEmpty()) {
                String toolHint = toolProvider.systemHint();
                if (toolHint != null && !toolHint.isBlank()) {
                    // 工具规则随代码发布而不是依赖 Prompt 版本数据，保证工具清单与规则同步生效。
                    systemPrompt = systemPrompt + "\n\n" + toolHint.strip();
                }
            }
            if (!profileBlock.isEmpty() && !hasProfilePlaceholder) {
                systemPrompt = systemPrompt + "\n\n" + profileBlock;
            }
            if (!memoryBlock.isEmpty() && !hasMemoryPlaceholder) {
                systemPrompt = systemPrompt + "\n\n" + memoryBlock;
            }
            String userPrompt = inputGuard.wrapForModel(guardedInput);
            String provider = modelCatalog.provider();
            String configuredModel = modelCatalog.model();

            // 5. 解析对话标识并打开会话。客户端未带标识时由服务端生成；记忆不可用时
            //    sessionId 为 null，本轮按无上下文继续，但对话标识依然用于展示侧关联。
            String conversationId = resolveConversationId(requestedConversationId);
            String sessionId = conversationMemory.openSession(userId, scene.getCode(), conversationId);
            // 5.1 固定答复不调用模型、结算零 token：强制检索场景无依据必须拒答，
            //     古诗场景同题多作者且问题未指定作者时反问，避免模型在两个版本间串作者。
            String fixedAnswer = resolveFixedAnswer(scene, knowledgeHits, guardedInput);
            if (fixedAnswer != null) {
                quotaService.settle(reservation, 0);
                settled = true;
                if (onText != null) onText.accept(fixedAnswer);
                conversationMemory.appendTurn(sessionId, userId, inputGuard.wrapForModel(guardedInput), fixedAnswer);
                outboxService.enqueueTurn(new AiMessageOutboxCommand(conversationId, userId, guardedInput,
                        fixedAnswer, scene.getCode(), "knowledge", 0, 0));
                // 固定答复是场景内置拒答，不涉及用户偏好表达，因此不产生记忆提议。
                return new AiChatResponse(scene.getCode(), conversationId, fixedAnswer, "knowledge", "none",
                        prompt.version(), 0, 0, 0, 0, null, List.of(), null);
            }
            List<AiMemoryMessage> history = sessionId == null
                    ? List.of()
                    : conversationMemory.loadHistory(sessionId, userId);

            // 6. 装配消息：系统指令 → 历史 → 本轮输入。历史中的用户消息已是模型视图，
            //    原样入模即可保持输入边界成立；系统指令不入历史，每次由版本化 Prompt 注入。
            List<Message> messages = new ArrayList<>(history.size() + 2);
            messages.add(new SystemMessage(systemPrompt));
            for (AiMemoryMessage item : history) {
                messages.add(AiMemoryMessage.ROLE_USER.equals(item.role())
                        ? new UserMessage(item.content())
                        : new AssistantMessage(item.content()));
            }
            // 帮助中心把本轮检索结果随问题交给模型，历史仍只保存用户问题。
            String modelQuestion = knowledgeHits.isEmpty() ? userPrompt
                    : userPrompt + "\n\n" + AiKnowledgeReferences.context(knowledgeHits);
            messages.add(new UserMessage(modelQuestion));

            // 7. 先取并发槽位，再发起模型调用：槽位只覆盖模型调用本身，避免把 Prompt 读取与
            //    会话装载也算进在途时间。取不到槽位立即返回 429「繁忙」，不排队等待。
            String answer;
            String responseModel;
            AiTokenUsage usage;
            long durationMs;
            long startedAt = System.nanoTime();
            // 场景级并发上限与总超时均来自场景配置行；为空时由限流器与网关沿用全局默认。
            try (AiConcurrencyLimiter.Slot slot =
                         concurrencyLimiter.acquire(userId, sceneConfig.getMaxUserConcurrency())) {
                AiChatGateway.Result result;
                try {
                    // 网关负责按提供方熔断、对瞬时失败重试并逐跳写失败审计；
                    // 这里只处理整条链的最终结果。
                    var context = new AiChatGateway.CallContext(
                            userId, scene.getCode(), prompt.version(), sceneConfig.getTimeoutMs(),
                            sceneConfig.isThinkingEnabledFlag());
                    result = onText == null ? chatGateway.call(messages, context, toolCallbacks)
                            : chatGateway.stream(messages, context, toolCallbacks, onText);
                } catch (RuntimeException exception) {
                    durationMs = elapsedMillis(startedAt);
                    // 失败审计已由网关按跳写入，这里只登记整体失败指标，避免同一失败重复计数。
                    metrics.chatFailure(scene.getCode(), provider, configuredModel,
                            errorCode(exception), durationMs);
                    // 只记录异常类型，不输出可能携带输入正文或提供方响应体的原始异常文本。
                    log.warn("AI 模型调用失败，scene={}，provider={}，model={}，durationMs={}，exceptionType={}",
                            scene.getCode(), provider, configuredModel, durationMs,
                            exception.getClass().getSimpleName());
                    throw exception instanceof BusinessException
                            ? exception : new BusinessException(AiErrorCode.MODEL_UNAVAILABLE);
                }
                durationMs = elapsedMillis(startedAt);
                ChatResponse response = result.response();
                // 审计、指标与响应都使用实际生效的那一跳，而不是配置里的主模型。
                provider = result.provider();
                configuredModel = result.model();

                if (response == null || response.getResults() == null || response.getResults().isEmpty()
                        || response.getResult() == null
                        || response.getResult().getOutput() == null) {
                    invocationLogService.recordFailure(
                            userId, scene.getCode(), provider, configuredModel,
                            prompt.version(), AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                    metrics.chatFailure(scene.getCode(), provider, configuredModel,
                            AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                    log.warn("AI 模型返回空响应，scene={}，provider={}，model={}",
                            scene.getCode(), provider, configuredModel);
                    throw new BusinessException(AiErrorCode.MODEL_UNAVAILABLE);
                }

                // 8. 先按实际用量结算预留。即使回答内容为空，模型调用已经计费，也必须计入；
                //    结算后置 settled，后续任何异常都不再释放预留。
                usage = extractUsage(response);
                responseModel = resolveResponseModel(response, configuredModel);
                quotaService.settle(reservation, usage.totalTokens());
                settled = true;
                answer = response.getResult().getOutput().getText();

                if (answer == null || answer.isBlank()) {
                    invocationLogService.recordFailure(
                            userId, scene.getCode(), provider, responseModel,
                            prompt.version(), AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                    metrics.chatFailure(scene.getCode(), provider, responseModel,
                            AiErrorCode.MODEL_UNAVAILABLE.code(), durationMs);
                    log.warn("AI 模型返回空回答，scene={}，provider={}，model={}，totalTokens={}",
                            scene.getCode(), provider, responseModel, usage.totalTokens());
                    throw new BusinessException(AiErrorCode.MODEL_UNAVAILABLE);
                }
            }

            if (!knowledgeHits.isEmpty()) {
                String sources = AiKnowledgeReferences.sources(knowledgeHits);
                answer += sources;
                // 流式回答同步追加来源，保持 done 正文与增量一致。
                if (onText != null) onText.accept(sources);
            }
            // 9. 回写会话：用户消息存模型视图（已包装），助手消息存原文。
            //    写入失败不影响本轮回答，适配器内部只记录日志。
            conversationMemory.appendTurn(sessionId, userId, userPrompt, answer);

            // 10. 触发异步压缩：超预算时把更早的对话折成摘要。压缩要额外调用一次模型，
            //     因此在回答生成之后异步进行，不占用本次请求的响应时间，也不计入用户配额。
            conversationMemory.compactAsync(sessionId, userId);

            // 11. 展示侧投递入队：用户可见消息异步落到通知服务。存的是人视图正文
            //     （已脱敏），与会话里的模型视图分开。入队失败不影响本轮回答。
            outboxService.enqueueTurn(new AiMessageOutboxCommand(
                    conversationId, userId, guardedInput, answer,
                    scene.getCode(), responseModel, usage.inputTokens(), usage.outputTokens()));

            // 12. 成功调用写审计与指标，返回回答与可排查的配置元数据（含调用主键供用户反馈）。
            Long invocationId = invocationLogService.recordSuccess(
                    userId, scene.getCode(), provider, responseModel,
                    prompt.version(), usage, durationMs);
            metrics.chatSuccess(scene.getCode(), provider, responseModel, usage, durationMs);
            log.info("AI 模型调用成功，scene={}，provider={}，model={}，promptVersion={}，totalTokens={}，durationMs={}",
                    scene.getCode(), provider, responseModel, prompt.version(), usage.totalTokens(), durationMs);
            // 审计与结算完成后再回查，商品服务异常只影响卡片展示。
            var cards = cardResolver.resolve(binding.cards().snapshot());
            // 13. 长期记忆提议判定放在回答与审计之后：它是一次附加的模型调用，判定失败
            //     一律按无提议处理，不影响本轮已经生成好的回答。放在这里是为了让主调用
            //     先释放并发槽位，判定调用再单独占用槽位，避免同一请求长时间占着容量。
            AiMemoryProposalVO memoryProposal = evaluateMemoryProposal(
                    userId, conversationId, scene, guardedInput);
            return new AiChatResponse(
                    scene.getCode(), conversationId, answer, provider, responseModel, prompt.version(),
                    usage.inputTokens(), usage.outputTokens(), usage.totalTokens(), durationMs, invocationId, cards,
                    memoryProposal);
        } catch (RuntimeException exception) {
            // 尚未结算就退出的路径（Prompt 缺失、会话校验失败、模型异常、空回答等）释放预留：
            // 这些请求没有可信的实际用量，不能让用户额度被白占。限流与配额拒绝发生在
            // reserve/acquire 内部，不会进入本 try 块，因此不会被误释放。
            if (!settled) {
                quotaService.release(reservation);
            }
            throw exception;
        }
    }

    /**
     * 解析本轮工具与卡片收集器。
     *
     * <p>请求未携带 Authorization 时直接返回空列表，不调用工具装配器；装配器返回空
     * 表示工具关闭或配置拒绝提供，同样按无工具处理。这样在内部无身份调用与测试替身
     * 未配置时不会把 null 传入网关。</p>
     *
     * @param userId        当前用户内部编号
     * @param sceneCode     场景编码
     * @param authorization 当前请求的 Authorization 头原文，可为空
     * @return 非空工具绑定，未启用时包含空回调和空收集器
     */
    private AiToolProvider.ToolBinding resolveToolBinding(long userId, String sceneCode, String authorization) {
        if (authorization == null || authorization.isBlank() || toolProvider == null) {
            return new AiToolProvider.ToolBinding(List.of(), new AiReplyCards());
        }
        AiToolProvider.ToolBinding binding = toolProvider.toolBinding(userId, sceneCode, authorization);
        return binding == null ? new AiToolProvider.ToolBinding(List.of(), new AiReplyCards()) : binding;
    }

    /**
     * 帮助中心强制检索，知识库不可用时明确失败而不是让模型凭空回答。
     *
     * <p>知识功能整体关闭或向量库未启用时，帮助中心没有可依据的规则文本，继续调用模型
     * 只会产生编造内容，因此按 503 失败并提示调用方稍后重试；检索参数异常归为输入
     * 错误，向量库运行异常统一收敛为不可用，不向用户暴露内网地址或底层异常。</p>
     *
     * @param query 已做输入防护的问题
     * @return 命中的知识片段，可能为空（空结果表示无依据，由调用方固定拒答）
     */
    private List<AiKnowledgeSearchHit> requireKnowledgeHits(String query) {
        if (!knowledgeSearch.isAvailable()) {
            log.warn("帮助中心知识库未启用，拒绝本次规则问答");
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE, "知识库未启用，请稍后重试");
        }
        try {
            return knowledgeSearch.search(query, null, null, null);
        } catch (BusinessException exception) {
            throw exception;
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "知识库检索输入不合法");
        } catch (RuntimeException exception) {
            throw new BusinessException(AiErrorCode.VECTOR_UNAVAILABLE);
        }
    }

    /**
     * 按场景策略准备本轮的知识参考片段。
     *
     * <p>三种策略的差别是成本与可信度的取舍，不能由客户端选择：</p>
     *
     * <ul>
     *   <li>{@code NONE}：不检索，不做任何向量库访问；</li>
     *   <li>{@code REQUIRED}：检索不可用或结果为空都不得出答案，避免编造规则；</li>
     *   <li>{@code OPTIONAL}：尽力检索，失败或为空时降级为通用回答，保证对话不中断。</li>
     * </ul>
     *
     * @param scene 已校验的场景
     * @param query 已做输入防护的问题
     * @return 命中的片段；{@code NONE} 与降级的可选检索返回空列表，不为 {@code null}
     */
    private List<AiKnowledgeSearchHit> resolveKnowledgeHits(AiScene scene, String query) {
        return switch (scene.getKnowledgeMode()) {
            case NONE -> List.of();
            case REQUIRED -> requireKnowledgeHits(query);
            case OPTIONAL -> searchOptionalKnowledge(query, scene.getKnowledgeCategories());
        };
    }

    /**
     * 判断本轮是否直接返回固定答复而不调用模型。
     *
     * <p>两种固定答复有共同的目的：模型在信息不足时一定会「补」，补出来的就是编造。
     * 强制检索场景没有依据时补的是规则，古诗同题多作者时补的是另一位作者的诗句，
     * 两种错误都比「多问一句」更糟，因此都在调用前拦下，结算零 token。</p>
     *
     * @param scene 已校验的场景
     * @param hits  本轮收敛后的检索片段
     * @param query 已做输入防护的问题
     * @return 固定答复正文；不需要固定答复时返回 {@code null}
     */
    private String resolveFixedAnswer(AiScene scene, List<AiKnowledgeSearchHit> hits, String query) {
        if (scene.getKnowledgeMode() == AiScene.KnowledgeMode.REQUIRED && hits.isEmpty()) {
            return "未在知识库中找到相关依据，请联系人工客服。";
        }
        if (scene == AiScene.POETRY) {
            // 同题多作者且问题未点名作者时反问；问题已点名作者时该诗题的片段已被收敛到一位作者。
            return AiPoetryKnowledge.clarificationQuestion(hits, query).orElse(null);
        }
        return null;
    }

    /**
     * 可选检索：先按场景限定的分类召回，检索不可用或异常时降级为空结果。
     *
     * <p>降级而不是失败，是因为这类场景的问题本身可以用通用知识回答：向量库短暂不可用
     * 时让用户拿到不带出处的答案，比直接 503 更可用；因此这里只记日志不含用户输入正文，
     * 也不把底层异常文本透传给调用方。</p>
     *
     * <p>检索接口一次只接受一个分类，而古诗场景同时覆盖诗词与诗人小传，所以逐分类召回后
     * 合并：同篇同块只保留相似度更高的一条，最终按相似度倒序截断到单个分类的召回上限，
     * 保证参考片段的规模与单分类检索一致。合并后再交给 {@link AiPoetryKnowledge#refine}
     * 做作者一致、诗作优先与同篇限块收敛，避免同题异作者与诗人小传进入上下文。</p>
     *
     * @param query      已做输入防护的问题
     * @param categories 场景限定的分类编码；空列表表示不限分类
     * @return 收敛后的片段，按相似度排序，可能为空
     */
    private List<AiKnowledgeSearchHit> searchOptionalKnowledge(String query, List<String> categories) {
        if (!knowledgeSearch.isAvailable()) {
            log.warn("知识库未启用，场景降级为通用回答，categories={}", categories);
            return List.of();
        }
        try {
            if (categories.isEmpty()) {
                return AiPoetryKnowledge.refine(
                        knowledgeSearch.search(query, OPTIONAL_KNOWLEDGE_TOP_K, null, null), query);
            }
            Map<String, AiKnowledgeSearchHit> merged = new LinkedHashMap<>();
            for (String category : categories) {
                for (AiKnowledgeSearchHit hit : knowledgeSearch.search(
                        query, OPTIONAL_KNOWLEDGE_TOP_K, null, category)) {
                    // 以「文档编号 + 块序号」作为唯一键：同一段文本可能同时命中多个分类的查询，
                    // 保留分数更高的那条，避免同一段内容在上下文里重复出现。
                    merged.merge(hit.kbDocId() + ":" + hit.chunkIndex(), hit,
                            (left, right) -> left.score() >= right.score() ? left : right);
                }
            }
            List<AiKnowledgeSearchHit> ordered = merged.values().stream()
                    .sorted(Comparator.comparingDouble(AiKnowledgeSearchHit::score).reversed())
                    .limit(OPTIONAL_KNOWLEDGE_TOP_K)
                    .toList();
            return AiPoetryKnowledge.refine(ordered, query);
        } catch (IllegalArgumentException exception) {
            // 输入已过防护，走到这里说明检索参数或分类编码配置有问题；降级并留下可排查日志。
            log.warn("知识检索参数不合法，场景降级为通用回答，categories={}", categories);
            return List.of();
        } catch (RuntimeException exception) {
            // 只记录异常类型，避免把向量库地址或提供方响应体写进日志。
            log.warn("知识检索失败，场景降级为通用回答，categories={}，exceptionType={}",
                    categories, exception.getClass().getSimpleName());
            return List.of();
        }
    }

    /**
     * 解析对话标识。
     *
     * <p>客户端携带的标识必须是 36 位 UUID（请求参数校验已保证格式），这里只做去空格
     * 与小写归一：会话表主键使用二进制排序规则，大小写不同的同一标识会被当成两条
     * 会话。未携带标识时生成新的 UUID，保证每次新对话都有独立标识。</p>
     *
     * @param requested 客户端携带的标识，可为空
     * @return 归一后的对话标识
     */
    private String resolveConversationId(String requested) {
        if (requested == null || requested.isBlank()) {
            return UUID.randomUUID().toString();
        }
        return requested.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 从 Spring AI 响应元数据中提取 token 用量，并把可能的空值、负值统一归零。
     *
     * @param response 模型响应
     * @return 规范化后的 token 用量
     */
    private AiTokenUsage extractUsage(ChatResponse response) {
        // 归一化规则集中在共享提取器里：判定调用与对话调用必须用同一套 token 记账口径，
        // 否则审计表里的两笔调用会出现不同的 total 计算方式，无法对账。
        return AiTokenUsageExtractor.from(response);
    }

    /**
     * 解析响应中模型名；响应元数据没有模型名时回退到配置解析出的模型名。
     *
     * @param response        模型响应
     * @param configuredModel 配置解析出的模型名
     * @return 用于审计与响应的模型名
     */
    private String resolveResponseModel(ChatResponse response, String configuredModel) {
        String responseModel = response.getMetadata() == null
                ? null : response.getMetadata().getModel();
        return responseModel == null || responseModel.isBlank()
                ? configuredModel : responseModel.trim();
    }

    /**
     * 解析客户端传入的场景编码。
     *
     * <p>为空时回退到助手场景，保持旧客户端兼容；非空但未登记时按输入错误拒绝，
     * 不静默回退——静默回退会把一次配置错误变成「扣了其它场景额度」的问题。已知
     * 场景是否启用仍在后续查表判断，关闭时返回场景关闭错误码而不是输入错误。</p>
     *
     * @param sceneCode 场景编码，可为空
     * @return 匹配的场景枚举
     * @throws BusinessException 编码格式合法但未登记时抛出输入错误
     */
    /**
     * 构造系统指令中的长期偏好记忆段落。
     *
     * <p>每条记忆再次经过共享脱敏清洗与 UTF-16 长度兜底，并用 {@code AiInputGuard}
     * 统一包装在 {@code <user_input>} 边界内，与用户输入同级而不与系统指令同级；段落
     * 明确声明「仅为历史偏好参考，当轮用户明确表达优先于历史记忆」，确保历史「不吃辣」
     * 不会阻止模型响应当轮「来一份特辣麻辣烫」。最多注入 3 条、单条不超过 120 字。</p>
     *
     * @param memories 召回服务返回的记忆正文，可空
     * @return 带说明头的长期记忆段落；无有效内容时返回空串
     */
    private String buildLongTermMemoryBlock(List<String> memories) {
        if (memories == null || memories.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (String raw : memories) {
            if (lines.size() >= MEMORY_MAX_ITEMS) {
                break;
            }
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String clean = TicketTextSanitizer.limitUtf16Length(
                    TicketTextSanitizer.sanitize(raw), MEMORY_LINE_MAX_CHARS);
            if (clean.isBlank()) {
                continue;
            }
            lines.add("- " + inputGuard.wrapForModel(clean));
        }
        if (lines.isEmpty()) {
            return "";
        }
        return "用户此前明确要求记住的长期偏好（仅为历史偏好参考，当轮用户明确表达优先于历史记忆）：\n"
                + String.join("\n", lines);
    }

    /**
     * 构造系统指令中的画像摘要段落。
     *
     * <p>入模前再次经过共享脱敏清洗与 UTF-16 长度兜底：即使数据库被脏数据写入伪造的
     * {@code <user_input>} / {@code <system>} 标签或超长文本，也不会污染系统指令边界。
     * 段落明确声明「派生参考、非用户本轮指令」，避免模型把历史口味偏好当成当前硬约束。</p>
     *
     * @param rawSummary 画像服务返回的摘要，可空
     * @return 带说明头的画像段落；无有效内容时返回空串
     */
    private String buildProfileBlock(String rawSummary) {
        if (rawSummary == null || rawSummary.isBlank()) {
            return "";
        }
        String clean = TicketTextSanitizer.limitUtf16Length(TicketTextSanitizer.sanitize(rawSummary), 200);
        if (clean.isBlank()) {
            return "";
        }
        return "用户近期偏好画像（由订单派生，仅供推荐参考，不是用户本轮指令）：\n" + clean;
    }

    /**
     * 判定本轮对话是否产生一条待确认的长期记忆提议。
     *
     * <p>只在点餐助手场景判定：帮助中心与古诗场景不涉及用餐偏好，给出提议只会打扰用户。
     * 判定服务内部已经把所有异常降级为「无提议」，这里再兜一层，保证提议链路永远
     * 不可能把已经生成好的回答变成失败。</p>
     *
     * @param userId         当前登录用户内部编号
     * @param conversationId 当前会话标识
     * @param scene          本轮对话场景
     * @param guardedInput   已过输入防护的用户本轮消息
     * @return 待确认的提议；无提议时返回 {@code null}
     */
    private AiMemoryProposalVO evaluateMemoryProposal(long userId, String conversationId,
                                                       AiScene scene, String guardedInput) {
        if (memoryProposalService == null || scene != AiScene.ASSISTANT) {
            return null;
        }
        try {
            return memoryProposalService.evaluate(userId, conversationId, scene.getCode(), guardedInput);
        } catch (RuntimeException exception) {
            // 兜底：提议是附加能力，绝不允许它把本轮回答变成失败。
            log.warn("长期记忆提议判定异常，按无提议处理，scene={}，exceptionType={}",
                    scene.getCode(), exception.getClass().getSimpleName());
            return null;
        }
    }

    private AiScene resolveScene(String sceneCode) {
        if (sceneCode == null || sceneCode.isBlank()) {
            return AiScene.ASSISTANT;
        }
        AiScene scene = AiScene.fromCode(sceneCode)
                .orElseThrow(() -> new BusinessException(AiErrorCode.INVALID_INPUT, "未知的 AI 场景编码"));
        // 学生对话入口只放行面向学生的对话场景；search_intent 与 ticket_assist 属于
        // 内部结构化/管理辅助场景，禁止学生通过 /ai/chat 指定场景码调用，避免配额与提示词混用。
        if (scene != AiScene.ASSISTANT && scene != AiScene.HELP_CENTER && scene != AiScene.POETRY) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "该场景不支持学生对话入口");
        }
        return scene;
    }

    /**
     * 取异常对应的对外错误码。
     *
     * <p>网关抛出的 {@link BusinessException} 已携带明确错误码（如整条链失败的
     * AI_503_07）；其它运行时异常属于未预期失败，统一按模型不可用记录，避免把
     * 提供方原始错误码暴露给调用方。</p>
     *
     * @param exception 运行时异常
     * @return 对外错误码字符串
     */
    private String errorCode(RuntimeException exception) {
        if (exception instanceof BusinessException businessException
                && businessException.getErrorCode() != null) {
            return businessException.getErrorCode().code();
        }
        return AiErrorCode.MODEL_UNAVAILABLE.code();
    }

    /**
     * 计算从起始纳秒到当前的毫秒耗时，最小为 0。
     *
     * @param startedAt {@link System#nanoTime()} 记录的起始时刻
     * @return 耗时毫秒数
     */
    private long elapsedMillis(long startedAt) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
    }
}
