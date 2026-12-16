package com.hbue.ordering.cart.service.impl;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.hbue.ordering.cart.config.CartProperties;
import com.hbue.ordering.cart.dto.request.CartReorderRequest;
import com.hbue.ordering.cart.error.CartErrorCode;
import com.hbue.ordering.cart.model.CartItemDO;
import com.hbue.ordering.cart.model.CartSelectionKey;
import com.hbue.ordering.cart.repository.CartRedisRepository;
import com.hbue.ordering.cart.service.CartReorderService;
import com.hbue.ordering.cart.vo.CartReorderFailureVO;
import com.hbue.ordering.cart.vo.CartReorderLineVO;
import com.hbue.ordering.cart.vo.CartReorderVO;
import com.hbue.ordering.cart.vo.CartRestoreResultVO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.order.api.client.OrderServiceClient;
import com.hbue.ordering.order.api.vo.OrderReorderItem;
import com.hbue.ordering.order.api.vo.OrderReorderSnapshotVO;
import com.hbue.ordering.product.api.client.ProductServiceClient;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticItem;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticResponse;
import com.hbue.ordering.product.api.vo.ProductQuoteDiagnosticLine;
import com.hbue.ordering.product.api.vo.ProductQuoteVO;
import com.hbue.ordering.product.api.vo.ProductUnavailableReason;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 再来一单实现：读订单快照 → 逐行核价 → 单脚本替换本窗口购物车。
 *
 * <p><b>语义是替换，不是追加。</b>学生点「再来一单」时的预期是"按上次那样再买一份"，
 * 追加会让结算页混入他之前选的其他菜，结果是多买、多付钱。替换能消掉这个问题，
 * 代价是可能覆盖学生正在挑的菜，因此本窗口非空时先返回确认码，由学生点头后才执行。</p>
 *
 * <p><b>清空与写入必须在同一个脚本里。</b>分两步做会留出"车是空的"中间态，
 * 弱网断连或进程重启时学生看到空车；两步之间也可能有别的加购被误删。
 * 仓储层的 {@link CartRedisRepository#replaceWindow} 承担这段原子脚本。</p>
 *
 * <p><b>可售行为零时绝不写入。</b>这是"先核价、后清空"顺序的意义：窗口停业或全部菜下架时，
 * 若先清空再发现加不上，学生的原购物车就没了。执行顺序在本类中是硬约束，不接受调换。</p>
 *
 * <p><b>幂等只防连点，不防"再来一次"。</b>去重键是客户端 {@code requestId}，作用域 60 秒：
 * 网络重试、代理重发、多端同时点都落在同一个键上，返回首次结果；
 * 但同一订单隔天再点属于正常需求，那时 {@code requestId} 已经不同，照常执行。</p>
 *
 * @author order-system
 * @date 2026-12-11
 */
@Service
public class CartReorderServiceImpl implements CartReorderService {

    /**
     * 日志对象，只记录动作与行数，不记录订单内容。
     */
    private static final Logger log = LoggerFactory.getLogger(CartReorderServiceImpl.class);

    /**
     * 订单状态：待支付。
     *
     * <p>订单服务的状态字段以中文标签对外（{@code OrderStatus} 的 label），
     * 这里按契约值比较而不是引入订单服务内部枚举——购物车只依赖 {@code order-api}，
     * 不应为了一个字符串把订单服务的实现类拉进依赖。</p>
     */
    private static final String ORDER_STATUS_PENDING_PAYMENT = "待支付";

    /**
     * 订单状态：已取消。
     *
     * <p>超时关单与顾客主动取消都会落到这个状态。回灌只由订单服务的超时链路触发，
     * 这里复核状态是为了防止"关单没有真正成立却写了购物车"。</p>
     */
    private static final String ORDER_STATUS_CANCELLED = "已取消";

    /**
     * 动作去重与结果缓存的存活时间。
     *
     * <p>取 60 秒：足以覆盖用户连点与客户端重试的窗口，又不会让"隔一分钟再点"被误判为重复。
     * 这两个 Key 到期后自动消失，不占用长期内存。</p>
     */
    private static final Duration ACTION_TTL = Duration.ofSeconds(60);

    /**
     * 动作 Key 前缀，与购物车数据 Key（{@code cart:user:}）分开命名空间，避免与购物车内容混淆。
     */
    private static final String ACTION_KEY_PREFIX = "cart:reorder:";

    /**
     * 购物车存储访问层。
     */
    private final CartRedisRepository repository;

    /**
     * 商品事实来源：逐行核价与当前价格。
     */
    private final ProductServiceClient productClient;

    /**
     * 订单快照读取：购买明细、窗口与状态。
     */
    private final OrderServiceClient orderClient;

    /**
     * 幂等闸门与结果缓存使用的 Redis 操作。
     */
    private final RedisOperationsService redis;

    /**
     * 结果缓存序列化，避免重复提交时重新读订单与核价。
     */
    private final ObjectMapper objectMapper;

    /**
     * 购物车容量与数量上限。
     */
    private final CartProperties properties;

    /**
     * 服务间共享内部令牌。
     *
     * <p>用字段注入而不是构造器参数：再来一单的既有单测直接 new 本类，
     * 保持构造器签名不变可以避免为了一个补偿入口重写全部测试；
     * 内部回灌未取到令牌时会在调用处按失败处理，不会退化成无凭据访问。</p>
     */
    @Value("${internal.scope.token:}")
    private String internalScopeToken;

    /**
     * 创建再来一单服务。
     *
     * @param repository    购物车存储访问层
     * @param productClient 商品核价客户端
     * @param orderClient   订单快照读取客户端
     * @param redis         通用 Redis 操作
     * @param objectMapper  JSON 序列化组件
     * @param properties    购物车约束配置
     */
    public CartReorderServiceImpl(CartRedisRepository repository, ProductServiceClient productClient,
                                  OrderServiceClient orderClient, RedisOperationsService redis,
                                  ObjectMapper objectMapper, CartProperties properties) {
        this.repository = repository;
        this.productClient = productClient;
        this.orderClient = orderClient;
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 执行再来一单。
     *
     * @param userId  当前顾客 ID
     * @param orderId 订单 ID
     * @param request 动作标识与替换确认
     * @return 写入与失败明细
     */
    @Override
    public CartReorderVO reorder(Long userId, Long orderId, CartReorderRequest request) {
        validateUser(userId);
        positiveId(orderId, "订单编号必须大于零");
        if (request == null || request.getRequestId() == null || request.getRequestId().isBlank()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请求标识不能为空");
        }
        String requestId = request.getRequestId().trim();
        if (requestId.length() > 64) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请求标识过长");
        }

        String guardKey = ACTION_KEY_PREFIX + userId + ":" + requestId;
        String resultKey = guardKey + ":result";
        Boolean acquired = redis.setIfAbsent(guardKey, "1", ACTION_TTL);
        if (acquired == null) {
            // Redis 无法确认是否抢到租约时不能继续：继续就可能重复清空购物车。
            throw unavailable("购物车暂时不可用，请稍后重试");
        }
        if (!acquired) {
            CartReorderVO cached = readCachedResult(resultKey);
            if (cached != null) {
                return cached;
            }
            // 首次请求还在执行（尚未写入结果）：让客户端稍后重试，不并发清两次车。
            throw new BusinessException(CommonErrorCode.CONFLICT, "操作正在处理中，请稍后重试");
        }

        try {
            CartReorderVO result = doReorder(userId, orderId, Boolean.TRUE.equals(request.getConfirmed()));
            writeCachedResult(resultKey, result);
            return result;
        } catch (RuntimeException exception) {
            // 失败时立刻释放租约：没有任何写入需要保护，且必须允许学生用同一个 requestId 立刻重试。
            // 若保留租约，一次「窗口停业」会让按钮在 60 秒内一直返回"处理中"，看起来像卡死。
            releaseGuard(guardKey);
            throw exception;
        }
    }

    /**
     * 订单超时取消后把菜品回灌到购物车。
     *
     * <p>三条硬约束，顺序不可调换：</p>
     * <ol>
     *   <li><b>只处理已取消的订单。</b>订单仍是待支付说明关单没有成立，此时写入购物车会让学生
     *       同时拥有一笔待支付订单和同一批菜的购物车，存在重复下单与重复扣款风险；</li>
     *   <li><b>购物车非空就跳过。</b>学生可能在等待支付期间重新挑了菜，自动回灌若按替换语义执行
     *       会删掉他新加的内容。这个判空同时是幂等保护：MQ 与兜底扫描同时触发时，
     *       第二次调用看到的是第一次写入的结果，不会重复写入；</li>
     *   <li><b>先核价、后写入。</b>已下架、规格失效、窗口停业的菜一律跳过，不把失效菜品塞回购物车。</li>
     * </ol>
     *
     * <p>与 {@link #doReorder} 的失败语义不同：这里任何失败都只记录在返回值里，
     * 不抛异常，因为调用方是已经提交的关单流程，回灌失败不能让关单回滚。</p>
     *
     * @param userId  订单所属用户 ID
     * @param orderId 已取消的订单 ID
     * @return 回灌结果
     */
    @Override
    public CartRestoreResultVO restoreAfterCancel(Long userId, Long orderId) {
        validateUser(userId);
        positiveId(orderId, "订单编号必须大于零");
        // 服务端发起的回灌没有学生 JWT，必须走内部令牌读取订单快照，
        // 不能复用依赖用户归属校验的再来一单入口。依赖失败按跳过处理，不抛给调用方。
        OrderReorderSnapshotVO order;
        try {
            order = fetchOrderInternal(orderId);
        } catch (RuntimeException exception) {
            return new CartRestoreResultVO(null, 0, 0, false, "订单快照暂不可用");
        }
        Long windowId = order.windowId();
        if (windowId == null || windowId < 1) {
            return new CartRestoreResultVO(null, 0, 0, false, "订单窗口信息异常");
        }
        if (!ORDER_STATUS_CANCELLED.equals(order.status())) {
            return new CartRestoreResultVO(windowId, 0, 0, false, "订单状态为" + order.status());
        }
        // 判空必须发生在任何写入之前：这是"不覆盖学生正在挑的菜"的唯一保证。
        for (CartItemDO row : repository.findAll(userId)) {
            if (windowId.equals(row.getWindowId())) {
                return new CartRestoreResultVO(windowId, 0, 0, false, "窗口购物车非空");
            }
        }
        List<OrderReorderItem> items = order.items();
        if (items == null || items.isEmpty()) {
            return new CartRestoreResultVO(windowId, 0, 0, false, "订单明细为空");
        }

        List<CartReorderFailureVO> failures = new ArrayList<>();
        Map<QuoteIdentity, PreparedRow> candidates = collectCandidates(items, failures);
        if (candidates.isEmpty()) {
            return new CartRestoreResultVO(windowId, 0, failures.size(), false, "订单菜品均不可识别");
        }
        // 商品核价同样必须换成内部令牌版本：宽松核价端点要求学生角色 JWT，
        // 关单后的补偿流程没有这个身份。依赖失败按跳过处理，不影响已提交的关单。
        ProductQuoteDiagnosticResponse diagnostic;
        try {
            diagnostic = diagnoseInternal(windowId, candidates.values());
        } catch (RuntimeException exception) {
            return new CartRestoreResultVO(windowId, 0, candidates.size(), false, "商品服务暂不可用");
        }
        if (!diagnostic.windowActive()) {
            // 窗口停业期间回灌没有意义，学生的购物车也保持原样。
            return new CartRestoreResultVO(windowId, 0, candidates.size(), false, "窗口已停业");
        }
        Map<QuoteIdentity, ProductQuoteDiagnosticLine> lines = indexLines(diagnostic, candidates.keySet());

        List<CartItemDO> rows = new ArrayList<>();
        for (PreparedRow candidate : candidates.values()) {
            ProductQuoteDiagnosticLine line = lines.get(candidate.identity());
            if (line == null) {
                failures.add(failure(candidate.item(), CartErrorCode.PRODUCT_UNAVAILABLE,
                        CartErrorCode.PRODUCT_UNAVAILABLE.message()));
                continue;
            }
            if (!line.available()) {
                failures.add(failureFor(candidate.item(), line));
                continue;
            }
            ProductQuoteVO quote = line.quote();
            // 与再来一单不同：字段不完整时按"该行不可回灌"跳过，而不是整批中止，
            // 因为回灌是尽力而为的补偿动作，不能因为一条脏数据把其他菜也丢掉。
            if (quote == null || quote.getProductId() == null || quote.getPrice() == null
                    || quote.getPrice().signum() < 0 || quote.getProductName() == null
                    || quote.getProductName().isBlank() || quote.getProductCode() == null
                    || quote.getProductCode().isBlank() || quote.getSpecificationText() == null) {
                failures.add(failure(candidate.item(), CartErrorCode.PRODUCT_UNAVAILABLE,
                        CartErrorCode.PRODUCT_UNAVAILABLE.message()));
                continue;
            }
            CartItemDO row = new CartItemDO();
            row.setWindowId(windowId);
            row.setProductId(quote.getProductId());
            row.setSelectionKey(CartSelectionKey.normalize(quote.getSelectionKey()));
            row.setQuantity(candidate.quantity());
            // 回灌的行就是学生想买的那批菜，默认参与结算。
            row.setChecked(true);
            row.setProductNameSnapshot(quote.getProductName());
            row.setProductCodeSnapshot(quote.getProductCode());
            row.setSpecificationTextSnapshot(quote.getSpecificationText());
            rows.add(row);
        }

        if (rows.isEmpty()) {
            return new CartRestoreResultVO(windowId, 0, failures.size(), false, "菜品均不可售");
        }
        // 此处不再走 guardReplacement：进入本方法时已确认本窗口购物车为空，无需替换确认。
        repository.replaceWindow(userId, windowId, rows);
        log.info("超时关单回灌购物车完成，userId={}, orderId={}, windowId={}, restored={}, skipped={}",
                userId, orderId, windowId, rows.size(), failures.size());
        return new CartRestoreResultVO(windowId, rows.size(), failures.size(), true, "");
    }

    /**
     * 把订单明细整理成"待核价行 + 已确定失败行"。
     *
     * <p>同菜同规格在订单里出现两次属于历史脏数据：合并数量而不是写两行同 Field，
     * 否则替换脚本会因重复行整批拒绝，学生一条菜也加不上。</p>
     *
     * @param items    订单明细快照
     * @param failures 收集"这条直接失败"的结果，方法内追加
     * @return 按规格身份去重后的待核价行，保持订单原有顺序
     */
    private Map<QuoteIdentity, PreparedRow> collectCandidates(List<OrderReorderItem> items,
                                                              List<CartReorderFailureVO> failures) {
        Map<QuoteIdentity, PreparedRow> candidates = new LinkedHashMap<>();
        for (OrderReorderItem item : items) {
            PreparedRow prepared = prepareRow(item, failures);
            if (prepared == null) {
                continue;
            }
            QuoteIdentity identity = prepared.identity();
            PreparedRow existing = candidates.get(identity);
            if (existing == null) {
                candidates.put(identity, prepared);
                continue;
            }
            int merged = existing.quantity() + prepared.quantity();
            if (merged > properties.maxQuantity()) {
                candidates.remove(identity);
                failures.add(failure(prepared.item(), CartErrorCode.QUANTITY_EXCEEDED,
                        "菜品数量超出购物车上限，请减少数量"));
                continue;
            }
            candidates.put(identity, new PreparedRow(prepared.item(), identity, merged));
        }
        return candidates;
    }

    /**
     * 真正的执行流程；顺序不可调换。
     *
     * @param userId    当前顾客 ID
     * @param orderId   订单 ID
     * @param confirmed 学生是否已确认替换
     * @return 执行结果
     */
    private CartReorderVO doReorder(Long userId, Long orderId, boolean confirmed) {
        OrderReorderSnapshotVO order = fetchOrder(orderId);
        Long windowId = order.windowId();
        if (windowId == null || windowId < 1) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单窗口信息异常，无法再来一单");
        }
        // 待支付订单不允许：同一单还没付，再下第二单只会制造两笔待支付订单。
        if (ORDER_STATUS_PENDING_PAYMENT.equals(order.status())) {
            throw new BusinessException(CartErrorCode.ORDER_NOT_REORDERABLE);
        }
        List<OrderReorderItem> items = order.items();
        if (items == null || items.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单明细为空，无法再来一单");
        }

        // 先把订单明细整理成"待核价行 + 已确定失败行"，订单脏数据在这里就地拦下。
        List<CartReorderFailureVO> failures = new ArrayList<>();
        Map<QuoteIdentity, PreparedRow> candidates = collectCandidates(items, failures);

        if (candidates.isEmpty()) {
            // 一条都整理不出来：直接返回失败明细，不读购物车、不写购物车。
            return result(windowId, List.of(), failures);
        }

        ProductQuoteDiagnosticResponse diagnostic = diagnose(windowId, candidates.values());
        if (!diagnostic.windowActive()) {
            // 窗口停业：整批中止，且必须发生在任何删除之前。
            throw new BusinessException(CartErrorCode.WINDOW_CLOSED);
        }
        Map<QuoteIdentity, ProductQuoteDiagnosticLine> lines = indexLines(diagnostic, candidates.keySet());

        List<CartItemDO> rows = new ArrayList<>();
        List<CartReorderLineVO> added = new ArrayList<>();
        for (PreparedRow candidate : candidates.values()) {
            ProductQuoteDiagnosticLine line = lines.get(candidate.identity());
            if (line == null) {
                // 商品服务没有返回该行：契约被破坏，按不可售处理，不用客户端数据兜底。
                failures.add(failure(candidate.item(), CartErrorCode.PRODUCT_UNAVAILABLE,
                        CartErrorCode.PRODUCT_UNAVAILABLE.message()));
                continue;
            }
            if (!line.available()) {
                failures.add(failureFor(candidate.item(), line));
                continue;
            }
            ProductQuoteVO quote = line.quote();
            // 可售行的字段必须完整：价格与名称是写入购物车的唯一来源，缺一个就不能写。
            if (quote == null || quote.getProductId() == null || quote.getPrice() == null
                    || quote.getPrice().signum() < 0 || quote.getProductName() == null
                    || quote.getProductName().isBlank() || quote.getProductCode() == null
                    || quote.getProductCode().isBlank() || quote.getSpecificationText() == null) {
                throw productUnavailable();
            }
            CartItemDO row = new CartItemDO();
            row.setWindowId(windowId);
            row.setProductId(quote.getProductId());
            row.setSelectionKey(CartSelectionKey.normalize(quote.getSelectionKey()));
            row.setQuantity(candidate.quantity());
            // 替换语义下这些行都是新写入的，必须参与结算；不存在需要沿用的旧勾选状态。
            row.setChecked(true);
            row.setProductNameSnapshot(quote.getProductName());
            row.setProductCodeSnapshot(quote.getProductCode());
            row.setSpecificationTextSnapshot(quote.getSpecificationText());
            rows.add(row);

            BigDecimal orderedUnitPrice = candidate.item().unitPrice();
            added.add(new CartReorderLineVO(quote.getProductId(), quote.getProductName(),
                    row.getSelectionKey(), quote.getSpecificationText(), candidate.quantity(),
                    quote.getPrice(), orderedUnitPrice,
                    quote.getPrice().multiply(BigDecimal.valueOf(candidate.quantity()))));
        }

        if (rows.isEmpty()) {
            // 一道菜都加不上：同样不写购物车，学生的原车原样保留。
            return result(windowId, List.of(), failures);
        }

        guardReplacement(userId, windowId, rows.size(), confirmed);
        repository.replaceWindow(userId, windowId, rows);
        log.info("再来一单替换购物车完成，userId={}, orderId={}, windowId={}, added={}, failed={}",
                userId, orderId, windowId, rows.size(), failures.size());
        return result(windowId, added, failures);
    }

    /**
     * 校验并整理一条订单明细。
     *
     * @param item     订单明细快照
     * @param failures 收集"这条直接失败"的结果
     * @return 可参与核价的行；数据非法时返回 {@code null} 并已写入失败列表
     */
    private PreparedRow prepareRow(OrderReorderItem item, List<CartReorderFailureVO> failures) {
        if (item == null || item.productId() == null || item.productId() < 1) {
            failures.add(failure(item, CommonErrorCode.BAD_REQUEST, "订单明细异常，无法识别菜品"));
            return null;
        }
        if (item.quantity() == null || item.quantity() < 1) {
            failures.add(failure(item, CommonErrorCode.BAD_REQUEST, "订单明细数量异常，无法再来一单"));
            return null;
        }
        // 数量上限在写入前就挡住：替换语义下数量等于订单数量，越界说明是历史脏数据，
        // 让这一条失败比整批被脚本拒绝更有用（其他菜仍能加入）。
        if (item.quantity() > properties.maxQuantity()) {
            failures.add(failure(item, CartErrorCode.QUANTITY_EXCEEDED,
                    CartErrorCode.QUANTITY_EXCEEDED.message()));
            return null;
        }
        List<Long> optionIds;
        try {
            optionIds = CartSelectionKey.optionIds(item.selectionKey());
        } catch (IllegalArgumentException invalidKey) {
            // 快照里的规格键坏了就无法还原规格，只能提示重新选择，不能猜一个规格去加购。
            failures.add(failure(item, CartErrorCode.SELECTION_EXPIRED,
                    CartErrorCode.SELECTION_EXPIRED.message()));
            return null;
        }
        String selectionKey = optionIds.isEmpty()
                ? CartSelectionKey.BASE
                : String.join("-", optionIds.stream().map(String::valueOf).toList());
        return new PreparedRow(item, new QuoteIdentity(item.productId(), selectionKey), item.quantity());
    }

    /**
     * 调用商品服务的宽松核价，一次拿到逐行结论。
     *
     * @param windowId 订单所属窗口
     * @param rows     待核价行
     * @return 逐行结论
     */
    private ProductQuoteDiagnosticResponse diagnose(Long windowId, Iterable<PreparedRow> rows) {
        return callDiagnose(() -> productClient.diagnoseQuote(diagnosticRequest(windowId, rows)));
    }

    /**
     * 服务间版本的宽松核价，用共享内部令牌代替学生 Bearer Token。
     *
     * <p>请求构造与结论校验都与学生版共用同一组方法，只有鉴权入口不同，
     * 防止两条链路出现"同一个菜一个说可售、一个说下架"的口径分叉。</p>
     *
     * @param windowId 订单所属窗口
     * @param rows     待核价行
     * @return 逐行结论
     */
    private ProductQuoteDiagnosticResponse diagnoseInternal(Long windowId, Iterable<PreparedRow> rows) {
        if (internalScopeToken == null || internalScopeToken.isBlank()) {
            // 未配置共享令牌时拒绝继续，避免带着空凭据调用内部接口。
            throw productUnavailable();
        }
        return callDiagnose(() -> productClient.diagnoseQuoteForRestore(
                diagnosticRequest(windowId, rows), internalScopeToken));
    }

    /**
     * 构造宽松核价请求并校验行数上限。
     *
     * @param windowId 订单所属窗口
     * @param rows     待核价行
     * @return 商品服务核价请求
     */
    private ProductQuoteDiagnosticRequest diagnosticRequest(Long windowId, Iterable<PreparedRow> rows) {
        ProductQuoteDiagnosticRequest request = new ProductQuoteDiagnosticRequest();
        request.setWindowId(windowId);
        List<ProductQuoteDiagnosticItem> requestItems = new ArrayList<>();
        for (PreparedRow row : rows) {
            ProductQuoteDiagnosticItem line = new ProductQuoteDiagnosticItem();
            line.setProductId(row.identity().productId());
            // 规格键在本地已规范化为升序，反解出来的选项数组与商品服务期望的顺序一致。
            line.setSelectedOptionIds(CartSelectionKey.optionIds(row.identity().selectionKey()));
            requestItems.add(line);
        }
        request.setItems(requestItems);
        if (requestItems.size() > ProductQuoteDiagnosticRequest.MAX_LINES) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单菜品种类超过上限，请分批下单");
        }
        return request;
    }

    /**
     * 统一校验宽松核价响应：失败一律按服务不可用处理，不能伪装成菜品下架。
     *
     * @param response 商品服务响应
     * @return 逐行结论
     */
    private ProductQuoteDiagnosticResponse callDiagnose(
            java.util.function.Supplier<ApiResponse<ProductQuoteDiagnosticResponse>> call) {
        try {
            // Feign 调用本身放在供应商里，确保传输异常也被下面的 catch 捕获。
            ApiResponse<ProductQuoteDiagnosticResponse> response = call.get();
            if (response == null
                    || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null) {
                throw productUnavailable();
            }
            return response.getData();
        } catch (FeignException exception) {
            // 宽松核价不处理规格 400：本接口的设计就是不因单行非法整批拒绝。
            throw productUnavailable();
        }
    }

    /**
     * 用"菜品 + 规范规格键"给核价结论建索引，并按请求集合校验响应契约。
     *
     * @param diagnostic 商品服务响应
     * @param requested  本次请求的行
     * @return 身份到结论的映射
     */
    private Map<QuoteIdentity, ProductQuoteDiagnosticLine> indexLines(
            ProductQuoteDiagnosticResponse diagnostic, Set<QuoteIdentity> requested) {
        List<ProductQuoteDiagnosticLine> lines = diagnostic.lines();
        if (lines == null) {
            throw productUnavailable();
        }
        Map<QuoteIdentity, ProductQuoteDiagnosticLine> indexed = new HashMap<>();
        for (ProductQuoteDiagnosticLine line : lines) {
            if (line == null || line.productId() == null) {
                // 缺行号或行号非法的结论无法与请求对齐，属于契约破坏。
                throw productUnavailable();
            }
            if (line.selectionKey() == null || line.selectionKey().isEmpty()) {
                // 请求行非法时商品服务回空键；此行不可用于写入，跳过即可，稍后按"未返回"判失败。
                continue;
            }
            String normalized;
            try {
                normalized = CartSelectionKey.normalize(line.selectionKey());
            } catch (IllegalArgumentException invalidKey) {
                throw productUnavailable();
            }
            QuoteIdentity identity = new QuoteIdentity(line.productId(), normalized);
            if (!requested.contains(identity) || indexed.putIfAbsent(identity, line) != null) {
                // 返回了请求里没有的行，或同一行返回两次：契约破坏，不能挑一条用。
                throw productUnavailable();
            }
        }
        return indexed;
    }

    /**
     * 把商品的不可售原因映射成购物车错误码与提示。
     *
     * <p>映射原则：原因决定动作，动作决定码。规格失效要重新选规格，菜单下架要刷新菜单，
     * 两者对学生是不同的操作，不能合并成一句"不可售"。</p>
     *
     * @param item 订单明细
     * @param line 商品服务结论
     * @return 失败明细
     */
    private CartReorderFailureVO failureFor(OrderReorderItem item, ProductQuoteDiagnosticLine line) {
        ProductUnavailableReason reason = line.reason();
        if (reason == ProductUnavailableReason.SPEC_INVALID
                || reason == ProductUnavailableReason.INVALID_REQUEST) {
            return failure(item, CartErrorCode.SELECTION_EXPIRED, messageOr(line, CartErrorCode.SELECTION_EXPIRED));
        }
        return failure(item, CartErrorCode.PRODUCT_UNAVAILABLE, messageOr(line, CartErrorCode.PRODUCT_UNAVAILABLE));
    }

    /**
     * 优先使用商品服务给出的中文原因，缺失时回落到错误码默认文案。
     *
     * @param line 商品服务结论
     * @param code 兜底错误码
     * @return 面向学生的原因
     */
    private String messageOr(ProductQuoteDiagnosticLine line, CartErrorCode code) {
        return line.reasonText() == null || line.reasonText().isBlank() ? code.message() : line.reasonText();
    }

    /**
     * 构造失败明细；菜品名称取订单快照，菜品下架后仍能告诉学生"是哪道菜"。
     *
     * @param item    订单明细，可为空
     * @param code    错误码
     * @param message 中文原因
     * @return 失败明细
     */
    private CartReorderFailureVO failure(OrderReorderItem item, CartErrorCode code, String message) {
        return new CartReorderFailureVO(
                item == null ? null : item.productId(),
                item == null ? null : item.productName(),
                item == null ? null : item.quantity(),
                code.code(), message);
    }

    /**
     * 构造失败明细（通用错误码，用于订单数据异常）。
     *
     * @param item    订单明细
     * @param code    通用错误码
     * @param message 中文原因
     * @return 失败明细
     */
    private CartReorderFailureVO failure(OrderReorderItem item, CommonErrorCode code, String message) {
        return new CartReorderFailureVO(
                item == null ? null : item.productId(),
                item == null ? null : item.productName(),
                item == null ? null : item.quantity(),
                code.code(), message);
    }

    /**
     * 替换前的确认与容量闸门：这两项都必须在写入之前，且都在可售行确定之后。
     *
     * <p>顺序很重要：先判"有没有可写的"，再判"要不要确认"。反过来会变成
     * "确认了却发现一道菜都加不上"，而此时学生的原车可能已经被清。</p>
     *
     * @param userId    当前顾客
     * @param windowId  订单所属窗口
     * @param newRows   即将写入的行数
     * @param confirmed 是否已确认替换
     */
    private void guardReplacement(Long userId, Long windowId, int newRows, boolean confirmed) {
        List<CartItemDO> existing = repository.findAll(userId);
        int inWindow = 0;
        for (CartItemDO row : existing) {
            if (windowId.equals(row.getWindowId())) {
                inWindow++;
            }
        }
        int otherWindows = existing.size() - inWindow;
        // 容量与脚本算法一致：其他窗口的行保留，本窗口的行会被替换，因此只计算"保留 + 新增"。
        if (otherWindows + newRows > properties.maxItems()) {
            throw new BusinessException(CartErrorCode.CART_FULL);
        }
        if (inWindow > 0 && !confirmed) {
            // 用中文文案承载条数：统一响应体不带业务数据，前端直接展示服务端句子即可。
            throw new BusinessException(CartErrorCode.REPLACE_CONFIRM_REQUIRED,
                    "购物车已有 " + inWindow + " 个菜品，再来一单会替换为本单的菜品");
        }
    }

    /**
     * 读取订单快照，把"读不到"统一表达为 503。
     *
     * <p>404 与越权由订单服务直接抛出业务异常，会原样穿透本方法；这里只兜传输故障与
     * 非成功响应，避免把"订单服务挂了"显示成"订单不存在"。</p>
     *
     * @param orderId 订单 ID
     * @return 订单快照投影
     */
    private OrderReorderSnapshotVO fetchOrder(Long orderId) {
        try {
            ApiResponse<OrderReorderSnapshotVO> response = orderClient.getOrderForReorder(orderId);
            if (response == null
                    || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null) {
                throw orderUnavailable();
            }
            return response.getData();
        } catch (FeignException exception) {
            throw orderUnavailable();
        }
    }

    /**
     * 服务端回灌专用：用共享内部令牌读取订单快照。
     *
     * <p>关闭了用户归属校验（调用方是订单服务自己，订单主键由它传入），
     * 但绝不退化为"无凭据读取"：令牌缺失时直接按依赖不可用处理。</p>
     *
     * @param orderId 订单 ID
     * @return 订单快照投影
     */
    private OrderReorderSnapshotVO fetchOrderInternal(Long orderId) {
        if (internalScopeToken == null || internalScopeToken.isBlank()) {
            throw orderUnavailable();
        }
        try {
            ApiResponse<OrderReorderSnapshotVO> response =
                    orderClient.getCartSnapshotForRestore(orderId, internalScopeToken);
            if (response == null
                    || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                    || response.getData() == null) {
                throw orderUnavailable();
            }
            return response.getData();
        } catch (FeignException exception) {
            throw orderUnavailable();
        }
    }

    /**
     * 组装结果，并统计价格变动行数。
     *
     * @param windowId        窗口 ID
     * @param added           成功行
     * @param failed          失败行
     * @return 执行结果
     */
    private CartReorderVO result(Long windowId, List<CartReorderLineVO> added,
                                 List<CartReorderFailureVO> failed) {
        BigDecimal amount = BigDecimal.ZERO;
        int priceChanged = 0;
        for (CartReorderLineVO line : added) {
            amount = amount.add(line.lineAmount());
            if (line.orderedUnitPrice() != null && line.unitPrice() != null
                    && line.unitPrice().compareTo(line.orderedUnitPrice()) != 0) {
                priceChanged++;
            }
        }
        return new CartReorderVO(windowId, added, failed, added.size(), failed.size(), amount, priceChanged);
    }

    /**
     * 读取幂等缓存结果。
     *
     * @param resultKey 结果 Key
     * @return 上次结果；不存在或无法解析时返回 {@code null}
     */
    private CartReorderVO readCachedResult(String resultKey) {
        String cached;
        try {
            cached = redis.getValue(resultKey);
        } catch (RuntimeException exception) {
            // 读缓存失败不等于动作失败：当作没有缓存，由上层返回"处理中"让客户端稍后重试。
            log.warn("再来一单结果缓存读取异常，resultKey={}", resultKey, exception);
            return null;
        }
        if (cached == null || cached.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(cached, CartReorderVO.class);
        } catch (JacksonException exception) {
            // 缓存内容坏了不影响正确性：当作没有缓存，由上层返回"处理中"或让客户端重试。
            log.warn("再来一单结果缓存无法解析，resultKey={}", resultKey, exception);
            return null;
        }
    }

    /**
     * 缓存本次结果，供同 {@code requestId} 的重复提交直接返回。
     *
     * @param resultKey 结果 Key
     * @param result    本次结果
     */
    private void writeCachedResult(String resultKey, CartReorderVO result) {
        try {
            redis.setValue(resultKey, objectMapper.writeValueAsString(result), ACTION_TTL);
        } catch (JacksonException exception) {
            // 缓存失败只影响"重复提交拿回同一结果"，不影响本次已完成的替换，因此不向上抛。
            log.warn("再来一单结果缓存失败，resultKey={}", resultKey, exception);
        } catch (RuntimeException exception) {
            // Redis 写入异常同样不能影响已经生效的替换：替换已完成，抛错会让客户端
            // 以为没成功而重试，虽然替换本身可重复执行，但没有必要制造这次的误解。
            log.warn("再来一单结果缓存写入异常，resultKey={}", resultKey, exception);
        }
    }

    /**
     * 释放动作租约。
     *
     * <p>用 {@code delete} 而不是"比较后删除"：租约值是固定占位，没有持有者语义，
     * 且释放只发生在本次请求的失败分支，重复删除是幂等的。</p>
     *
     * @param guardKey 动作 Key
     */
    private void releaseGuard(String guardKey) {
        try {
            redis.delete(guardKey);
        } catch (RuntimeException exception) {
            // 释放失败会由 TTL 兜底，不影响本次错误返回给学生。
            log.warn("再来一单动作租约释放失败，guardKey={}", guardKey, exception);
        }
    }

    /**
     * 校验收货人身份。
     *
     * @param userId JWT 中的用户 ID
     */
    private void validateUser(Long userId) {
        if (userId == null || userId < 1) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录用户身份无效");
        }
    }

    /**
     * 校验路径参数编号。
     *
     * @param id      编号
     * @param message 非法时的提示
     */
    private void positiveId(Long id, String message) {
        if (id == null || id < 1) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, message);
        }
    }

    /**
     * 商品服务故障、降级或响应契约破坏统一返回 503。
     *
     * @return 服务不可用异常
     */
    /**
     * 构造基础设施不可用异常：Redis 租约或状态无法确认时使用，提示客户端稍后重试。
     *
     * @param message 面向客户端的提示
     * @return HTTP 503 对应业务异常
     */
    private BusinessException unavailable(String message) {
        return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, message);
    }

    private BusinessException productUnavailable() {
        return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用，请稍后重试");
    }

    /**
     * 订单服务故障统一返回 503，不伪装成"订单不存在"。
     *
     * @return 服务不可用异常
     */
    private BusinessException orderUnavailable() {
        return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "订单信息暂时无法读取，请稍后重试");
    }

    /**
     * 菜品与规格组合构成购物车行身份，与 {@code CartServiceImpl} 的定义保持一致。
     *
     * @param productId    菜品 ID
     * @param selectionKey 规范规格键
     */
    private record QuoteIdentity(Long productId, String selectionKey) {
    }

    /**
     * 整理后的待写入行：订单明细 + 身份 + 最终数量。
     *
     * @param item     订单明细快照
     * @param identity 行身份
     * @param quantity 合并后的数量
     */
    private record PreparedRow(OrderReorderItem item, QuoteIdentity identity, int quantity) {
    }
}
