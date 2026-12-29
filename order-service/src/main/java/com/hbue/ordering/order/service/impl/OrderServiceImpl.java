package com.hbue.ordering.order.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.error.RemoteErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.DataScopeService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.coupon.api.client.CouponServiceClient;
import com.hbue.ordering.coupon.api.dto.CouponLockRequest;
import com.hbue.ordering.coupon.api.dto.CouponReleaseRequest;
import com.hbue.ordering.coupon.api.vo.CouponLockVO;
import com.hbue.ordering.order.api.error.OrderErrorCode;
import com.hbue.ordering.order.api.vo.OrderPaidSalesSnapshotVO;
import com.hbue.ordering.order.dto.request.OrderCreateRequest;
import com.hbue.ordering.order.dto.request.OrderItemCreateRequest;
import com.hbue.ordering.order.enums.OrderStatus;
import com.hbue.ordering.order.mapper.OrderItemMapper;
import com.hbue.ordering.order.mapper.OrderMapper;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.model.OrderItemDO;
import com.hbue.ordering.order.notification.CancellationNotificationTcc;
import com.hbue.ordering.order.recommendation.OrderSpecificationSnapshot;
import com.hbue.ordering.order.service.MerchantNotificationPublisher;
import com.hbue.ordering.order.service.OrderPersistenceService;
import com.hbue.ordering.order.service.OrderService;
import com.hbue.ordering.order.vo.OrderDetailVO;
import com.hbue.ordering.order.vo.OrderPageVO;
import com.hbue.ordering.order.vo.OrderStatusVO;
import com.hbue.ordering.order.vo.PaymentCloseVO;
import com.hbue.ordering.product.api.client.ProductServiceClient;
import com.hbue.ordering.product.api.dto.ProductQuoteItemRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteResponse;
import com.hbue.ordering.product.api.vo.ProductQuoteVO;
import com.hbue.ordering.stock.api.client.StockServiceClient;
import com.hbue.ordering.stock.api.dto.StockDeductRequest;
import com.hbue.ordering.stock.api.dto.StockItemRequest;
import com.hbue.ordering.stock.api.dto.StockRestoreRequest;
import com.hbue.ordering.user.api.client.UserServiceClient;
import com.hbue.ordering.user.api.vo.UserBasicVO;
import feign.FeignException;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 订单业务服务实现。
 *
 * @author order-system
 * @date 2026-09-28
 */
@Service
public class OrderServiceImpl
        extends ServiceImpl<OrderMapper, OrderDO>
        implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    /**
     * 单个订单允许的最大菜品行数。
     */
    private static final int MAX_ORDER_ITEMS = OrderCreateRequest.MAX_ITEM_COUNT;

    /**
     * 新订单的初始状态。
     */
    private static final String INITIAL_ORDER_STATUS = "待支付";

    /**
     * 订单表 DECIMAL(10,2) 能保存的最大金额。
     */
    private static final BigDecimal MAX_ORDER_AMOUNT =
            new BigDecimal("99999999.99");

    /**
     * 审计动作：商家推进订单状态。
     */
    private static final String ORDER_STATUS_ADVANCE = "ORDER_STATUS_ADVANCE";

    /**
     * 审计目标类型：订单。
     */
    private static final String ORDER_TARGET_TYPE = "ORDER";

    /**
     * 用户服务远程客户端。
     */
    private final UserServiceClient userServiceClient;

    /**
     * 商品服务核价客户端。
     */
    private final ProductServiceClient productServiceClient;

    /**
     * 订单头和明细原子持久化服务。
     */
    private final OrderPersistenceService orderPersistenceService;

    /**
     * 订单明细 Mapper。
     */
    private final OrderItemMapper orderItemMapper;

    /**
     * 数据范围判定服务。
     */
    private final DataScopeService dataScopeService;

    /**
     * 管理操作审计日志记录器。
     */
    private final ManagementAuditLogger auditLogger;

    /**
     * 库存服务内部扣减客户端。
     */
    private final StockServiceClient stockServiceClient;

    /**
     * 优惠券服务内部客户端；锁券/释放随当前 Seata 全局事务提交或回滚。
     */
    private final CouponServiceClient couponServiceClient;

    /**
     * 服务间内部接口共享密钥，调用库存与优惠券服务时通过请求头传递。
     */
    private final String internalScopeToken;

    /** 商家待办通知投递器；订单支付成功后提示店主接单。 */
    private final MerchantNotificationPublisher merchantNotifications;

    private com.hbue.ordering.order.feign.PaymentCloseClient paymentClose;

    @Autowired
    void setPaymentClose(com.hbue.ordering.order.feign.PaymentCloseClient client) {
        this.paymentClose = client;
    }

    @Value("${notification.cancel-tcc.enabled:false}")
    private boolean cancellationNotificationEnabled;
    private ObjectProvider<CancellationNotificationTcc> cancellationNotification;

    @Autowired
    void setCancellationNotification(ObjectProvider<CancellationNotificationTcc> provider) {
        this.cancellationNotification = provider;
    }

    /**
     * 创建订单业务服务。
     *
     * @param userServiceClient       用户服务远程客户端
     * @param productServiceClient    商品服务核价客户端
     * @param orderPersistenceService 订单原子持久化服务
     * @param orderItemMapper         订单明细 Mapper
     * @param dataScopeService        数据范围判定服务
     * @param auditLogger             管理操作审计日志记录器
     * @param stockServiceClient      库存服务内部扣减客户端
     * @param couponServiceClient     优惠券服务内部锁定与释放客户端
     * @param internalScopeToken      服务间内部接口共享密钥
     * @param merchantNotifications   商家待办通知投递器
     */
    public OrderServiceImpl(
            UserServiceClient userServiceClient,
            ProductServiceClient productServiceClient,
            OrderPersistenceService orderPersistenceService,
            OrderItemMapper orderItemMapper,
            DataScopeService dataScopeService,
            ManagementAuditLogger auditLogger,
            StockServiceClient stockServiceClient,
            CouponServiceClient couponServiceClient,
            @Value("${internal.scope.token:}") String internalScopeToken,
            MerchantNotificationPublisher merchantNotifications
    ) {
        this.userServiceClient = userServiceClient;
        this.productServiceClient = productServiceClient;
        this.orderPersistenceService = orderPersistenceService;
        this.orderItemMapper = orderItemMapper;
        this.dataScopeService = dataScopeService;
        this.auditLogger = auditLogger;
        this.stockServiceClient = stockServiceClient;
        this.couponServiceClient = couponServiceClient;
        this.internalScopeToken = internalScopeToken;
        this.merchantNotifications = merchantNotifications;
    }

    /**
     * 远程查询用户基础信息。
     *
     * @param userId 用户 ID
     * @return 用户基础信息
     */
    @Override
    public UserBasicVO getUserBasic(Long userId) {
        // 用户信息属于 user-service 的数据边界，订单服务通过 Feign 获取，不直接读取用户库。
        ApiResponse<UserBasicVO> response = userServiceClient.getUserById(userId);
        // 远程调用无响应或返回失败时，不把不完整数据继续用于订单业务。
        if (response == null
                || !CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    "用户服务暂时不可用"
            );
        }
        return response.getData();
    }

    /**
     * 查询当前用户的订单详情。
     *
     * @param userId  当前登录用户 ID
     * @param orderId 订单 ID
     * @return 订单及其菜品快照
     */
    @Override
    public OrderDetailVO getOrderDetailById(Long userId, Long orderId) {
        // 将订单不存在和不属于当前用户统一按 404 返回，避免泄露订单是否存在。
        OrderDO orderDO = getById(orderId);
        if (orderDO == null || !userId.equals(orderDO.getUserId())) {
            // 越权访问同样按不存在处理，避免泄露他人订单是否存在；
            // 用专用码而非通用 NOT_FOUND，前端才能确定「该退回列表」而不是留在空白详情页。
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }

        // 用户展示信息通过用户服务查询；菜品名称和价格来自下单时保存的明细快照。
        UserBasicVO userBasicVO = getUserBasic(orderDO.getUserId());
        return OrderDetailVO.from(
                orderDO,
                userBasicVO,
                orderItemMapper.selectByOrderId(orderId)
        );
    }

    /**
     * 创建订单，商品价格始终以商品服务返回值为准。
     *
     * <p>整个方法运行在 Seata 全局事务中：先由数据库唯一约束确定幂等赢家，再按需锁券、
     * 保存优惠金额快照并扣减库存。任一环节失败（包括券服务拒绝、库存不足或远程不可用）
     * 都会回滚订单、优惠券锁定和库存分支，避免留下没有对应订单的资源占用。</p>
     *
     * @param userId         当前登录用户 ID
     * @param idempotencyKey 客户端幂等键
     * @param request        窗口、菜品清单、可选用户券 ID 和备注
     * @return 新订单详情；同键同请求时返回已有订单
     */
    @Override
    @GlobalTransactional(name = "create-order-deduct-stock", rollbackFor = Exception.class)
    public OrderDetailVO createOrder(
            Long userId,
            String idempotencyKey,
            OrderCreateRequest request
    ) {
        // 在访问数据库和远程服务前校验幂等键及业务字段，尽早拒绝无效请求。
        validateIdempotencyKey(idempotencyKey);
        validateCreateRequest(request);

        // 请求摘要用于区分同一幂等键下的安全重试与内容不同的新请求。
        String requestHash = calculateRequestHash(request);
        // 先查已有记录以快速处理普通重试；并发首次请求仍由数据库唯一约束兜底。
        OrderDO existingOrder = baseMapper.selectByUserIdAndIdempotencyKey(
                userId,
                idempotencyKey
        );
        if (existingOrder != null) {
            return replayOrder(existingOrder, requestHash);
        }

        // 商品价格和可售状态以商品服务的核价结果为准，不信任客户端提交的价格。
        List<ProductQuoteVO> productQuotes = queryProductQuotes(request);
        // 将核价结果固化为订单明细快照，避免商品后续改价影响已创建订单。
        List<OrderItemDO> orderItems = buildOrderItems(request, productQuotes);
        // 总金额从服务端计算的行金额累加，并在写库前检查数据库 DECIMAL 字段上限。
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (OrderItemDO orderItem : orderItems) {
            totalAmount = totalAmount.add(orderItem.getLineAmount());
        }
        if (totalAmount.compareTo(MAX_ORDER_AMOUNT) > 0) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "订单总金额超出系统限制"
            );
        }

        // 下单前确认用户服务仍能确认该用户存在；报价成功不代表用户资料读取一定成功。
        UserBasicVO userBasicVO = getUserBasic(userId);
        if (userBasicVO == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }

        // 订单号、初始状态、版本号和请求摘要由服务端生成，客户端不能指定持久化字段。
        OrderDO orderDO = buildOrder(
                userId,
                idempotencyKey,
                request,
                requestHash,
                totalAmount
        );

        try {
            // 先让数据库唯一约束选出幂等赢家，再锁券；败者不会先占券后因订单冲突而错误提交券状态。
            orderPersistenceService.saveOrderWithItems(orderDO, orderItems);
        } catch (DuplicateKeyException exception) {
            // 原子写入事务已回滚；使用新的一致性读取取得并发请求的赢家订单。
            OrderDO concurrentOrder = baseMapper.selectByUserIdAndIdempotencyKey(
                    userId,
                    idempotencyKey
            );
            if (concurrentOrder == null) {
                throw exception;
            }
            return replayOrder(concurrentOrder, requestHash);
        }

        // 锁券在订单唯一插入后执行，保证并发幂等失败不会锁定一张未创建的订单券。
        applySelectedCoupon(orderDO, orderItems, request.getUserCouponId());
        // 订单优惠快照与库存扣减仍处于同一 Seata 事务；任一服务失败都回滚锁券和订单写入。
        deductStock(orderDO.getOrderNo(), userId, request);

        return OrderDetailVO.from(orderDO, userBasicVO, orderItems);
    }

    /**
     * 按服务端商品报价锁定顾客选择的券并保存金额快照；客户端提交的金额从不参与优惠计算。
     *
     * @param order        已先写入订单库并生成订单号的订单
     * @param items        已由商品服务核价形成的订单明细
     * @param userCouponId 顾客选择的本人持券 ID；为空时不调用优惠券服务
     */
    private void applySelectedCoupon(OrderDO order, List<OrderItemDO> items, Long userCouponId) {
        if (userCouponId == null) return;
        if (order.getTotalAmount() == null || order.getTotalAmount().signum() <= 0) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "零金额订单不能使用优惠券");
        }

        ApiResponse<CouponLockVO> response;
        try {
            // 内部身份由服务间共享密钥传递；用户、窗口和门槛金额均来自已认证主体及服务端报价。
            response = couponServiceClient.lock(internalScopeToken, CouponLockRequest.builder()
                    .userCouponId(userCouponId)
                    .userId(order.getUserId())
                    .orderNo(order.getOrderNo())
                    .windowId(order.getWindowId())
                    .eligibleAmount(order.getTotalAmount())
                    .build());
        } catch (RuntimeException exception) {
            log.warn("锁定优惠券远程调用失败，订单号={}", order.getOrderNo(), exception);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "优惠券服务暂时不可用");
        }
        if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            String code = response == null ? null : response.getCode();
            String message = response == null ? null : response.getMessage();
            if (code == null || code.isBlank()) {
                // 既没有数据也没有码，说明返回体本身不成立，属于依赖故障而非业务拒绝。
                throw new BusinessException(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "优惠券服务返回了无效的锁券结果"
                );
            }
            // 内接口把业务失败编进 200 响应的 code 里，这里原样保留下游的码、文案与状态。
            // 早期版本按三类通用码压平，导致「未达门槛」和「已过期」到学生端都只是
            // COMMON_409，前端无法给出「加购」还是「换券」的不同引导。
            throw new BusinessException(
                    RemoteErrorCode.of(code, message, resolveRemoteStatus(code)),
                    message == null || message.isBlank() ? "所选优惠券已不可用，请刷新后重试" : message
            );
        }

        CouponLockVO coupon = response.getData();
        BigDecimal discount = coupon.getDiscountAmount();
        if (coupon.getUserCouponId() == null || !userCouponId.equals(coupon.getUserCouponId())
                || coupon.getTitle() == null || coupon.getTitle().isBlank() || coupon.getTitle().length() > 120
                || discount == null) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "优惠券服务返回了无效的锁券结果");
        }
        try {
            // 数据库金额列为两位小数；不静默舍入券服务返回的非法高精度金额。
            discount = discount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "优惠券服务返回了无效的优惠金额");
        }
        if (discount.signum() <= 0 || discount.compareTo(order.getTotalAmount()) >= 0) {
            // 订单系统没有“零元支付”状态流，因此即使远端错误返回全额抵扣也必须拒绝。
            throw new BusinessException(CommonErrorCode.CONFLICT, "优惠金额必须小于订单金额");
        }

        // 分摊快照先在内存中完整校验，再一次性写入订单头和全部明细；任何失败触发 Seata 回滚。
        allocateCouponDiscount(order, items, userCouponId, coupon.getTitle(), discount);
        orderPersistenceService.applyCouponSnapshot(order, items);
    }

    /**
     * 构造一个原样透传下游业务码的业务异常。
     *
     * <p>下游内接口在 200 响应体里回传自己的码（如 {@code STOCK_409_01}）。上游必须原样保留，
     * 否则学生端只能读文案猜原因，「库存不足可以改数量」和「菜品已下架」会挤在同一个通用码里。</p>
     *
     * <p>但下游也可能返回空响应体或没有码的失败。那种情况不是业务拒绝而是依赖故障，
     * 必须退回服务不可用：用空码构造 {@link RemoteErrorCode} 会直接抛
     * {@link IllegalArgumentException}，把一次可解释的下游故障变成 500 内部错误。</p>
     *
     * @param code            下游错误码，可为 null
     * @param message         下游提示，可为 null
     * @param fallbackMessage 下游未给码或文案时使用的中文提示
     * @return 可直接抛出的业务异常
     */
    private BusinessException remoteFailure(String code, String message, String fallbackMessage) {
        if (code == null || code.isBlank()) {
            return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, fallbackMessage);
        }
        return new BusinessException(
                RemoteErrorCode.of(code, message, resolveRemoteStatus(code)),
                message == null || message.isBlank() ? fallbackMessage : message);
    }

    /**
     * 从「域_状态_序号」格式的码值中取出 HTTP 状态。
     *
     * <p>内接口返回 200 时，真实状态只存在于码值里（如 {@code COUPON_409_05}），
     * 不解析就只能在本地猜一个。猜错的代价很实际：把 409 猜成 400 会让前端
     * 提示「请求参数有误」，把 503 猜成 409 则会让学生反复重试一个服务故障。</p>
     *
     * @param code 下游错误码
     * @return 码值中的状态段；不符合约定或超出 4xx/5xx 时返回 409（券失败的默认语义）
     */
    private int resolveRemoteStatus(String code) {
        String[] segments = code.split("_");
        if (segments.length >= 2) {
            try {
                int status = Integer.parseInt(segments[1]);
                if (status >= 400 && status <= 599) {
                    return status;
                }
            } catch (NumberFormatException ignored) {
                // 码值不遵循约定时退回冲突语义，不因解析失败丢掉业务失败本身。
            }
        }
        return 409;
    }

    /**
     * 按各行原价占比计算分摊，金额以分为单位；最后一行承接剩余金额，保证总额严格守恒。
     * 当早期行的四舍五入可能使剩余优惠超过后续商品金额时，向当前行补足最低必要分值，
     * 避免把某一行优惠分摊成负实付金额或产生负尾差。
     *
     * @param order        服务端已计算的订单总金额快照
     * @param items        按订单行顺序排列的商品金额快照
     * @param userCouponId 已由优惠券服务成功锁定的用户券 ID
     * @param couponTitle  下单时固定的优惠券标题
     * @param discount     优惠券服务核定的两位小数优惠金额
     */
    private void allocateCouponDiscount(OrderDO order, List<OrderItemDO> items, Long userCouponId,
                                        String couponTitle, BigDecimal discount) {
        BigDecimal grossAmount = order.getTotalAmount();
        BigDecimal remainingDiscount = discount;
        BigDecimal remainingGross = grossAmount;
        BigDecimal discountSum = BigDecimal.ZERO;
        BigDecimal payableSum = BigDecimal.ZERO;
        for (int index = 0; index < items.size(); index++) {
            OrderItemDO item = items.get(index);
            BigDecimal lineGross = item == null ? null : item.getLineAmount();
            if (lineGross == null || lineGross.signum() < 0) {
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "订单明细金额快照无效");
            }
            BigDecimal lineDiscount;
            if (index == items.size() - 1) {
                lineDiscount = remainingDiscount;
            } else {
                BigDecimal roundedShare = discount.multiply(lineGross)
                        .divide(grossAmount, 2, RoundingMode.HALF_UP);
                BigDecimal grossAfterLine = remainingGross.subtract(lineGross);
                BigDecimal minimumToFitRemaining = remainingDiscount.subtract(grossAfterLine).max(BigDecimal.ZERO);
                lineDiscount = roundedShare.max(minimumToFitRemaining)
                        .min(remainingDiscount).min(lineGross).setScale(2, RoundingMode.UNNECESSARY);
            }
            BigDecimal linePayable = lineGross.subtract(lineDiscount);
            if (lineDiscount.signum() < 0 || linePayable.signum() < 0) {
                throw new BusinessException(CommonErrorCode.CONFLICT, "优惠券分摊金额无效");
            }
            item.setLineDiscountAmount(lineDiscount);
            item.setLinePayableAmount(linePayable);
            discountSum = discountSum.add(lineDiscount);
            payableSum = payableSum.add(linePayable);
            remainingDiscount = remainingDiscount.subtract(lineDiscount);
            remainingGross = remainingGross.subtract(lineGross);
        }
        BigDecimal payable = grossAmount.subtract(discount).setScale(2, RoundingMode.UNNECESSARY);
        if (remainingDiscount.signum() != 0 || discountSum.compareTo(discount) != 0
                || payableSum.compareTo(payable) != 0) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "优惠券分摊金额不守恒");
        }
        order.setUserCouponId(userCouponId);
        order.setCouponTitleSnapshot(couponTitle);
        order.setDiscountAmount(discount);
        order.setPayableAmount(payable);
    }

    /**
     * 调用库存服务扣减本单菜品库存。
     *
     * <p>只有库存服务返回成功业务码才算扣减成功；库存不足等业务失败会保留原始提示抛出，
     * 库存服务不可用则按 503 抛出。两种失败都会让调用方的全局事务回滚订单写入，
     * 绝不会出现「订单已落库但库存未扣减」的超卖窗口。</p>
     *
     * @param orderNo 订单号，作为库存流水的幂等业务单据号
     * @param userId  下单用户 ID，作为库存流水操作者
     * @param request 创建订单请求，提供档口与菜品明细
     */
    private void deductStock(
            String orderNo,
            Long userId,
            OrderCreateRequest request
    ) {
        // 多规格会让同一菜品在订单中出现多行；库存仍按菜品维护，因此先合并总份数。
        Map<Long, Long> quantitiesByProduct = new TreeMap<>();
        for (OrderItemCreateRequest item : request.getItems()) {
            quantitiesByProduct.merge(item.getProductId(), item.getQuantity().longValue(), Long::sum);
        }
        List<StockItemRequest> stockItems = toStockItems(quantitiesByProduct);

        StockDeductRequest deductRequest = StockDeductRequest.builder()
                // 订单号是库存扣减的幂等键，重复下单请求不会重复扣减同一订单的库存。
                .bizRef(orderNo)
                .windowId(request.getWindowId())
                .items(stockItems)
                .operatorId(userId)
                .remark(request.getRemark())
                .build();

        // 内部接口不携带用户 JWT，改由共享密钥鉴权。
        ApiResponse<Void> response = stockServiceClient.deduct(
                internalScopeToken,
                deductRequest
        );

        if (response == null) {
            // 无响应说明远程调用异常，按服务不可用处理，触发全局回滚。
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    "库存服务暂时不可用"
            );
        }
        if (CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
            return;
        }

        // 库存内接口用 200 + 业务码回传失败原因（如 STOCK_409_01 库存不足、STOCK_404_01 无库存记录）。
        // 必须原样透传而不是压成通用 CONFLICT：这是下单主链路上学生遇到最多的失败，
        // 「库存不足，请调整购买数量」和「部分菜品已下架」需要的处置完全不同，
        // 只给一个 COMMON_409 会让前端只能读文案猜，无法稳定地引导用户改数量或删菜品。
        throw remoteFailure(response.getCode(), response.getMessage(), "库存扣减失败，请调整后重试");
    }

    /**
     * 把同菜的规格明细合并成库存服务现有的菜品级请求，并拒绝超出其 Integer 数量字段的合计。
     *
     * @param quantitiesByProduct 按商品 ID 汇总后的长整型数量
     * @return 商品 ID 唯一且数量可由库存服务准确表示的请求明细
     */
    private List<StockItemRequest> toStockItems(Map<Long, Long> quantitiesByProduct) {
        List<StockItemRequest> stockItems = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : quantitiesByProduct.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0
                    || entry.getValue() > Integer.MAX_VALUE) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "同一菜品的购买总数超出库存服务限制");
            }
            stockItems.add(StockItemRequest.builder()
                    .productId(entry.getKey()).quantity(entry.getValue().intValue()).build());
        }
        return stockItems;
    }

    /**
     * 顾客取消自己尚未支付的订单。
     *
     * @param userId  当前登录顾客 ID
     * @param orderId 订单 ID
     * @return 订单状态变更结果
     */
    @Override
    @GlobalTransactional(name = "cancel-order-restore-stock", rollbackFor = Exception.class)
    public OrderStatusVO cancelOrder(Long userId, Long orderId) {
        return cancelPendingOrder(userId, orderId, false);
    }

    @Override
    @GlobalTransactional(name = "expire-order-restore-stock", rollbackFor = Exception.class)
    public OrderStatusVO cancelExpiredOrder(Long orderId) {
        OrderDO current = getOrderForStatusChange(orderId);
        if (getCurrentStatus(current) != OrderStatus.PENDING_PAYMENT)
            return OrderStatusVO.builder().orderId(orderId).status(current.getStatus()).build();
        if (System.currentTimeMillis() < com.hbue.ordering.order.util.OrderPaymentDeadline.epochMillis(current))
            throw new BusinessException(CommonErrorCode.CONFLICT, "订单尚未到支付截止时间");
        return cancelPendingOrder(current.getUserId(), orderId, true);
    }

    private OrderStatusVO cancelPendingOrder(Long userId, Long orderId, boolean automatic) {
        // 先确认订单归属；随后状态机校验确保已支付或履约中的订单不能由顾客取消。
        OrderDO orderDO = getOrderForStatusChange(orderId);
        if (userId == null || !userId.equals(orderDO.getUserId())) {
            // 对其他用户的订单按不存在处理，避免泄露订单信息。
            // 越权访问同样按不存在处理，避免泄露他人订单是否存在；
            // 用专用码而非通用 NOT_FOUND，前端才能确定「该退回列表」而不是留在空白详情页。
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }

        // 仅允许待支付订单取消，实际更新仍由状态与版本号条件保护并发写入。
        OrderStatus currentStatus = getCurrentStatus(orderDO);
        if (currentStatus == OrderStatus.CANCELLED) {
            // 成功后的网络重试不重复执行回补。
            return OrderStatusVO.builder().orderId(orderId).status(currentStatus.getLabel()).build();
        }
        if (currentStatus != OrderStatus.PENDING_PAYMENT
                || !currentStatus.canTransitionTo(OrderStatus.CANCELLED)) {
            // 带上真实状态名：只说「不能取消」学生猜不到是自己已经付过款，
            // 还是会反复点取消；明确告诉他当前状态才能引导他去申请售后。
            throw new BusinessException(OrderErrorCode.ORDER_NOT_CANCELLABLE,
                    "订单当前为「" + currentStatus.getLabel() + "」，无法取消");
        }

        // 关单请求本身可能超时或返回失败；支付库可能已经置位关闭，而订单取消并未成立，因此同样要补偿。
        ApiResponse<PaymentCloseVO> closure;
        try {
            closure = paymentClose.close(orderId, internalScopeToken);
        } catch (RuntimeException exception) {
            reopenPaymentGate(orderId);
            throw exception;
        }
        if (closure == null || !CommonErrorCode.SUCCESS.code().equals(closure.getCode())) {
            reopenPaymentGate(orderId);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法确认支付关闭结果，请稍后重试");
        }
        var closeResult = closure.getData();
        if (closeResult == null) {
            reopenPaymentGate(orderId);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "支付服务没有返回关单结果");
        }
        if ("PAID".equals(closeResult.status())) {
            // 关单与支付成功竞争时，支付服务返回其持久化的 success_time，订单不能自行用当前时间补猜。
            // 款项已到账不能撤销关闭意图，否则后续回调可能在已支付订单上再次记账。
            if (closeResult.paidAt() == null)
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "无法确认支付成功时间，请稍后重试");
            return markOrderPaid(orderId, closeResult.paidAt());
        }
        if (!"CLOSED".equals(closeResult.status())) {
            reopenPaymentGate(orderId);
            throw new BusinessException(CommonErrorCode.CONFLICT, "支付结果待确认，不能取消订单");
        }
        try {
            // 关闭期间订单可能已被成功支付推进，重新读取版本后再竞争取消。
            orderDO = getOrderForStatusChange(orderId);
            if (getCurrentStatus(orderDO) == OrderStatus.CANCELLED)
                return OrderStatusVO.builder().orderId(orderId).status(OrderStatus.CANCELLED.getLabel()).build();
            if (getCurrentStatus(orderDO) != OrderStatus.PENDING_PAYMENT) throw invalidStatusTransition();

            // 先竞争状态迁移权，再回补：取消与支付竞争时只有取消成功的一方能回补。
            // 任一远程失败均抛异常，由全局事务回滚取消状态与库存分支。
            OrderStatusVO result = persistStatusTransition(orderDO, OrderStatus.CANCELLED);
            List<OrderItemDO> orderItems = orderItemMapper.selectByOrderId(orderId);
            if (orderItems == null || orderItems.isEmpty()) {
                throw new BusinessException(CommonErrorCode.CONFLICT, "订单缺少菜品明细，无法回补库存");
            }
            // 规格分行不拆分库存；向库存服务提交每道菜的合计回补数量，保持其现有幂等键语义。
            Map<Long, Long> quantitiesByProduct = new TreeMap<>();
            for (OrderItemDO item : orderItems) {
                quantitiesByProduct.merge(item.getProductId(), item.getQuantity().longValue(), Long::sum);
            }
            List<StockItemRequest> stockItems = toStockItems(quantitiesByProduct);
            ApiResponse<Void> response;
            try {
                response = stockServiceClient.restore(internalScopeToken,
                        StockRestoreRequest.builder()
                                .bizRef(orderDO.getOrderNo()).windowId(orderDO.getWindowId())
                                .items(stockItems).operatorId(automatic ? null : userId)
                                .remark(automatic ? "订单十五分钟未支付自动取消" : "顾客取消待支付订单").build());
            } catch (RuntimeException exception) {
                log.warn("取消订单时调用库存回补失败：订单 {}", orderId, exception);
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "库存服务暂时不可用，请稍后重试取消");
            }
            if (response == null) {
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "库存服务暂时不可用，请稍后重试取消");
            }
            if (!CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                // 与扣减一致：保留库存服务的业务码，避免把「库存记录不存在」这类可解释的拒绝
                // 变成一句笼统的「库存回补失败」。
                throw remoteFailure(response.getCode(), response.getMessage(), "库存回补失败，请稍后重试取消");
            }
            if (cancellationNotificationEnabled) {
                CancellationNotificationTcc participant = cancellationNotification.getIfAvailable();
                if (participant == null || !participant.prepare(orderId, orderDO.getVersion() + 1, userId))
                    throw new IllegalStateException("取消通知事务准备失败");
            }
            // 只有支付已确认关闭、订单取消和库存回补均成功后才释放券；远程失败抛出以回滚整个 Seata 事务。
            releaseCoupon(orderDO);
            return result;
        } catch (RuntimeException exception) {
            // 关单已确认且不存在成功支付，但取消本身未能提交（状态迁移/回补/释放券失败，全局事务回滚）。
            // 支付库的关闭标记不随 Seata 回滚，这里补偿撤销，避免订单仍是待支付却永久无法支付。
            reopenPaymentGate(orderId);
            throw exception;
        }
    }

    /**
     * 尽力撤销支付入口的关闭意图。
     *
     * <p>补偿发生在订单取消失败路径上，不能因为补偿本身失败而掩盖原始异常，因此只记录告警。
     * 若补偿未生效，支付入口会保持关闭直至订单超时自动取消；该情况会留下可检索的告警日志。</p>
     *
     * <p>并发前置判断：MQ 延迟消息与数据库兜底扫描会同时命中同一笔超时订单，两方都走到这里时，
     * 只有真正失败的一方需要撤销关闭意图。若订单已被另一方成功取消（或已被支付推进），
     * 重新开放支付入口会让一笔库存已回补的已取消订单再次可付，属于资金风险，因此先复核状态。</p>
     *
     * @param orderId 取消失败的订单主键
     */
    private void reopenPaymentGate(Long orderId) {
        try {
            // 回读当前状态：读失败按"无法确认"处理，宁可保持关闭也不误开放支付。
            OrderDO current = getById(orderId);
            if (current != null && !OrderStatus.PENDING_PAYMENT.getLabel().equals(current.getStatus())) {
                log.info("订单已不在待支付状态，跳过撤销支付关闭意图：订单 {}，当前状态 {}", orderId, current.getStatus());
                return;
            }
            ApiResponse<Void> response = paymentClose.reopen(orderId, internalScopeToken);
            if (response == null || !CommonErrorCode.SUCCESS.code().equals(response.getCode()))
                log.warn("撤销支付入口关闭意图未确认：订单 {}", orderId);
        } catch (RuntimeException exception) {
            log.warn("撤销支付入口关闭意图失败：订单 {}", orderId, exception);
        }
    }

    /**
     * 释放已绑定到待支付订单的锁定券；优惠券服务按订单号复核状态并以 Seata undo 支持整体回滚。
     *
     * @param order 已成功迁移为已取消的订单快照
     */
    private void releaseCoupon(OrderDO order) {
        if (order.getUserCouponId() == null) return;
        ApiResponse<Void> response;
        try {
            response = couponServiceClient.release(internalScopeToken, new CouponReleaseRequest(order.getOrderNo()));
        } catch (RuntimeException exception) {
            log.warn("释放订单优惠券远程调用失败，订单号={}", order.getOrderNo(), exception);
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "优惠券服务暂时不可用，请稍后重试取消");
        }
        if (response != null && CommonErrorCode.SUCCESS.code().equals(response.getCode())) return;
        // 券服务在这里返回的是「券已被核销」「订单与券不匹配」等可解释的业务拒绝，
        // 透传原码让取消失败的原因可被前端区分，而不是统一成 CONFLICT。
        throw remoteFailure(
                response == null ? null : response.getCode(),
                response == null ? null : response.getMessage(),
                "优惠券释放失败，请稍后重试取消");
    }

    /**
     * 商家按合法履约顺序推进订单状态。
     *
     * <p>先做细粒度数据范围校验：订单属私有数据，越权与不存在对外表现一致，
     * 统一返回 404；再校验状态机（待支付→已支付由支付回调独占，此处必然拒绝）。</p>
     *
     * @param operatorId   当前登录操作者 ID
     * @param orderId      订单 ID
     * @param targetStatus 目标状态
     * @return 订单状态变更结果
     */
    @Override
    public OrderStatusVO advanceOrderStatus(
            Long operatorId,
            Long orderId,
            OrderStatus targetStatus
    ) {
        if (targetStatus == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "订单目标状态不能为空"
            );
        }

        OrderDO orderDO = getOrderForStatusChange(orderId);

        // 订单属私有数据：不在操作者范围内时按不存在处理，避免探测订单是否存在。
        if (!dataScopeService.canAccessWindow(
                operatorId,
                orderDO.getWindowId()
        )) {
            // 越权访问同样按不存在处理，避免泄露他人订单是否存在；
            // 用专用码而非通用 NOT_FOUND，前端才能确定「该退回列表」而不是留在空白详情页。
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }

        OrderStatus currentStatus = getCurrentStatus(orderDO);
        if (!currentStatus.canBeAdvancedByManagerTo(targetStatus)) {
            // 非法状态推进也写审计记录，便于追踪管理端的拒绝操作。
            auditLogger.record(
                    operatorId,
                    ORDER_STATUS_ADVANCE,
                    ORDER_TARGET_TYPE,
                    orderId,
                    currentStatus.getLabel(),
                    targetStatus.getLabel(),
                    false
            );
            throw invalidStatusTransition();
        }

        // 先确认数据库状态迁移成功，再记录成功审计，避免审计日志领先于真实状态。
        OrderStatusVO statusVO = persistStatusTransition(
                orderDO,
                targetStatus
        );
        auditLogger.record(
                operatorId,
                ORDER_STATUS_ADVANCE,
                ORDER_TARGET_TYPE,
                orderId,
                currentStatus.getLabel(),
                targetStatus.getLabel(),
                true
        );
        return statusVO;
    }

    /**
     * 支付回调驱动的内部订单推进：待支付到已支付。
     *
     * <p>并发场景下两个回调同时到达时，乐观锁只允许一个赢家；
     * 输家回读订单，若订单已被推进为已支付则按幂等成功处理。</p>
     *
     * @param orderId 订单 ID
     * @return 订单状态变更结果
     */
    @Override
    public OrderStatusVO markOrderPaid(Long orderId, java.time.LocalDateTime paidAt) {
        // 未携带渠道时沿用原路径，保持旧调用方与既有测试的调用契约不变。
        return doMarkOrderPaid(orderId, paidAt, null);
    }

    /**
     * 携带支付渠道快照的支付确认入口。
     *
     * <p>渠道为空或空白时直接回到两参数版本，避免无渠道的旧调用产生额外分支；
     * 渠道只写入订单快照列，不改变状态机、幂等或并发处理逻辑。</p>
     */
    @Override
    public OrderStatusVO markOrderPaid(Long orderId, java.time.LocalDateTime paidAt, String channelCode) {
        if (paidAt == null) throw new BusinessException(CommonErrorCode.BAD_REQUEST, "缺少支付服务确认的支付成功时间");
        String normalized = normalizePayChannel(channelCode);
        return doMarkOrderPaid(orderId, paidAt, normalized);
    }

    /**
     * 支付确认的公共流程：状态机校验、条件更新、并发输家幂等回读。
     *
     * @param orderId   订单 ID
     * @param paidAt    支付服务确认的支付成功时间
     * @param payChannel 规范化后的渠道编码；null 表示调用方未提供
     * @return 订单状态变更结果
     */
    private OrderStatusVO doMarkOrderPaid(Long orderId, java.time.LocalDateTime paidAt, String payChannel) {
        if (paidAt == null) throw new BusinessException(CommonErrorCode.BAD_REQUEST, "缺少支付服务确认的支付成功时间");
        // 支付通知可能重放或并发到达，先读取状态并按状态机判定是否允许推进。
        OrderDO orderDO = getOrderForStatusChange(orderId);
        OrderStatus currentStatus = getCurrentStatus(orderDO);

        if (currentStatus == OrderStatus.REFUNDED || currentStatus == OrderStatus.PAID || currentStatus == OrderStatus.PREPARING
                || currentStatus == OrderStatus.WAITING_FOR_PICKUP || currentStatus == OrderStatus.COMPLETED) {
            // 重复的支付成功通知按幂等成功处理。
            return OrderStatusVO.builder()
                    .orderId(orderId)
                    .status(currentStatus.getLabel())
                    .build();
        }
        if (currentStatus != OrderStatus.PENDING_PAYMENT
                || !currentStatus.canTransitionTo(OrderStatus.PAID)) {
            throw invalidStatusTransition();
        }

        try {
            // 状态与版本号条件更新用于竞争唯一写入权，防止重复通知重复推进订单。
            return persistPaidTransition(orderDO, paidAt, payChannel);
        } catch (BusinessException conflictException) {
            // 并发回调竞争失败时回读订单：已被推进为已支付则幂等成功。
            OrderDO latestOrder = getById(orderId);
            if (latestOrder != null
                    && OrderStatus.PAID.getLabel().equals(latestOrder.getStatus())) {
                return OrderStatusVO.builder()
                        .orderId(orderId)
                        .status(OrderStatus.PAID.getLabel())
                        .build();
            }
            throw conflictException;
        }
    }

    /**
     * 规范化支付渠道编码：去空白并转大写，空值返回 null，超过 32 个字符拒绝。
     *
     * @param channelCode 原始渠道编码
     * @return 规范化后的编码或 null
     */
    private static String normalizePayChannel(String channelCode) {
        if (channelCode == null) return null;
        String normalized = channelCode.trim().toUpperCase(java.util.Locale.ROOT);
        if (normalized.isEmpty()) return null;
        if (normalized.length() > 32) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "支付渠道编码过长");
        }
        return normalized;
    }

    /**
     * 查询订单已支付的最小销量事实，供统计服务处理旧版 ID-only/V2 MQ 事件。
     *
     * <p>快照包含应付金额，保证统计服务在兼容历史消息时也能补全销售额，而不需要跨库读取订单表。</p>
     *
     * @param orderId 订单主键
     * @return 含原始菜品购买份数、不可变支付时间和应付金额的快照
     */
    @Override
    public OrderPaidSalesSnapshotVO getPaidSalesSnapshot(Long orderId) {
        OrderDO order = getOrderForStatusChange(orderId);
        OrderStatus status = getCurrentStatus(order);
        if (order.getPaidAt() == null || !(status == OrderStatus.PAID || status == OrderStatus.PREPARING
                || status == OrderStatus.WAITING_FOR_PICKUP || status == OrderStatus.COMPLETED || status == OrderStatus.REFUNDED)) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "订单没有可统计的成功支付事实");
        }
        List<OrderItemDO> orderItems = orderItemMapper.selectByOrderId(orderId);
        if (orderItems == null || orderItems.isEmpty()) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "已支付订单缺少菜品明细");
        }
        List<OrderPaidSalesSnapshotVO.Item> items = orderItems.stream()
                .map(item -> new OrderPaidSalesSnapshotVO.Item(item.getItemId(), item.getProductId(),
                        item.getProductNameSnapshot(), item.getQuantity(), item.getLineAmount()))
                .toList();
        return new OrderPaidSalesSnapshotVO(order.getOrderId(), order.getPaidAt(), order.getWindowId(),
                order.getPayableAmount(), order.getPayChannel(), items);
    }

    /**
     * 查询待变更状态的订单；订单不存在时返回统一 404。
     *
     * @param orderId 订单 ID
     * @return 订单持久化对象
     */
    private OrderDO getOrderForStatusChange(Long orderId) {
        // 各状态变更入口复用此查询，统一处理订单缺失和对应 404 错误码。
        OrderDO orderDO = getById(orderId);
        if (orderDO == null) {
            // 越权访问同样按不存在处理，避免泄露他人订单是否存在；
            // 用专用码而非通用 NOT_FOUND，前端才能确定「该退回列表」而不是留在空白详情页。
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return orderDO;
    }

    /**
     * 将数据库中的状态值转换为订单状态枚举。
     *
     * @param orderDO 订单持久化对象
     * @return 当前订单状态
     */
    private OrderStatus getCurrentStatus(OrderDO orderDO) {
        // 将数据库展示值映射回领域枚举，业务迁移规则集中由 OrderStatus 管理。
        OrderStatus currentStatus = OrderStatus.findByLabel(
                orderDO.getStatus()
        );
        if (currentStatus == null || orderDO.getVersion() == null) {
            // 数据库存量状态或版本号不符合约定时按内部数据异常处理。
            throw new BusinessException(
                    CommonErrorCode.INTERNAL_ERROR,
                    "订单状态数据异常"
            );
        }
        return currentStatus;
    }

    /**
     * 执行带旧状态及版本号条件的原子状态更新。
     *
     * @param orderDO      已读取的订单
     * @param targetStatus 已校验的目标状态
     * @return 订单状态变更结果
     */
    private OrderStatusVO persistStatusTransition(
            OrderDO orderDO,
            OrderStatus targetStatus
    ) {
        // 把读取到的旧状态和版本号一并交给持久化层，避免并发请求覆盖彼此的状态变更。
        boolean updated = orderPersistenceService.updateStatusIfUnchanged(
                orderDO.getOrderId(),
                orderDO.getStatus(),
                orderDO.getVersion(),
                targetStatus.getLabel()
        );
        if (!updated) {
            // 其他请求已先完成迁移，避免用旧状态覆盖新状态。
            throw invalidStatusTransition();
        }

        // 只有数据库确认受影响行数为 1 才返回变更成功。
        return OrderStatusVO.builder()
                .orderId(orderDO.getOrderId())
                .status(targetStatus.getLabel())
                .build();
    }

    /**
     * 通过支付专用 CAS 写入 paid_at；失败的并发请求由调用方回读状态并按原规则幂等处理。
     */
    private OrderStatusVO persistPaidTransition(OrderDO order, java.time.LocalDateTime paidAt, String payChannel) {
        // 无渠道时走原三参数持久化，保持旧调用链路的 SQL 与测试桩完全一致；
        // 有渠道时走带 pay_channel 的 CAS，渠道与支付时间在同一事务中固化。
        boolean updated = payChannel == null
                ? orderPersistenceService.markPaidIfUnchanged(order.getOrderId(), order.getVersion(), paidAt)
                : orderPersistenceService.markPaidIfUnchanged(order.getOrderId(), order.getVersion(), paidAt, payChannel);
        if (!updated) throw invalidStatusTransition();
        // 只有条件更新赢家才发布商家待办；重复回调与并发输家不再通知。
        merchantNotifications.newOrder(order);
        return OrderStatusVO.builder().orderId(order.getOrderId()).status(OrderStatus.PAID.getLabel()).build();
    }

    /**
     * 创建统一的订单状态冲突异常。
     *
     * @return 状态不合法或并发更新冲突异常
     */
    private BusinessException invalidStatusTransition() {
        // 原提示「订单当前状态不允许执行该操作」既没说清是什么状态，也没告诉用户能做什么。
        // 这类冲突的绝大多数成因是页面数据已过期（另一处操作先推进了状态），
        // 因此给一个可操作的码，前端据此刷新而不是原地重试。
        return new BusinessException(
                OrderErrorCode.ORDER_STATUS_CHANGED
        );
    }

    /**
     * 校验幂等键是否符合数据库列约束。
     *
     * @param idempotencyKey 客户端幂等键
     */
    private void validateIdempotencyKey(String idempotencyKey) {
        // 输入约束与数据库幂等键列保持一致，避免空键或过长键进入持久化流程。
        if (idempotencyKey == null
                || idempotencyKey.isBlank()
                || idempotencyKey.length() > 128) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "Idempotency-Key 不能为空且不能超过 128 个字符"
            );
        }
    }

    /**
     * 校验订单业务字段并拒绝重复的菜品规格行。
     *
     * @param request 创建订单请求
     */
    private void validateCreateRequest(OrderCreateRequest request) {
        // 校验窗口、明细集合及单次明细数量，防止空订单和超量请求进入核价链路。
        if (request == null
                || request.getWindowId() == null
                || request.getWindowId() <= 0
                || (request.getUserCouponId() != null && request.getUserCouponId() <= 0)
                || request.getItems() == null
                || request.getItems().isEmpty()
                || request.getItems().size() > MAX_ORDER_ITEMS) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "订单请求参数无效"
            );
        }

        // 相同菜品可以按不同规格分行；完全相同的选择组合仍须合并到 quantity，避免重复行。
        Set<String> productSelections = new HashSet<>();
        for (OrderItemCreateRequest item : request.getItems()) {
            if (item == null
                    || item.getProductId() == null
                    || item.getProductId() <= 0
                    || item.getQuantity() == null
                    || item.getQuantity() <= 0) {
                throw new BusinessException(
                        CommonErrorCode.BAD_REQUEST,
                        "菜品 ID 或数量无效"
                );
            }
            List<Long> rawOptionIds = item.getSelectedOptionIds();
            if (rawOptionIds != null && (rawOptionIds.size() > 10
                    || rawOptionIds.stream().anyMatch(id -> id == null || id <= 0)
                    || new HashSet<>(rawOptionIds).size() != rawOptionIds.size())) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "菜品规格选项无效");
            }
            List<Long> selectedOptionIds = normalizedSelectedOptionIds(item);
            if (!productSelections.add(quoteKey(item.getProductId(), selectionKey(selectedOptionIds)))) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "相同菜品与规格不能重复提交");
            }
        }
    }

    /**
     * 调用商品服务批量核价并校验统一响应。
     *
     * @param request 创建订单请求
     * @return 商品服务返回的可售菜品和当前价格
     */
    private List<ProductQuoteVO> queryProductQuotes(
            OrderCreateRequest request
    ) {
        // 逐行提交商品 ID 与选项 ID；商品服务负责规格归属、必选规则和最终价格校验。
        ProductQuoteRequest quoteRequest = new ProductQuoteRequest();
        quoteRequest.setWindowId(request.getWindowId());
        List<ProductQuoteItemRequest> quoteItems = new ArrayList<>();
        for (OrderItemCreateRequest item : request.getItems()) {
            ProductQuoteItemRequest quoteItem = new ProductQuoteItemRequest();
            quoteItem.setProductId(item.getProductId());
            quoteItem.setSelectedOptionIds(normalizedSelectedOptionIds(item));
            quoteItems.add(quoteItem);
        }
        quoteRequest.setItems(quoteItems);

        ApiResponse<ProductQuoteResponse> response;
        try {
            response = productServiceClient.quote(quoteRequest);
        } catch (FeignException exception) {
            // 商品服务以HTTP 400报告失效规格，映射为顾客可修正的请求错误；其它HTTP故障视为依赖失败。
            if (exception.status() == 400) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "规格选择无效，请刷新菜单后重试");
            }
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务暂时不可用");
        }
        if (response != null && CommonErrorCode.BAD_REQUEST.code().equals(response.getCode())) {
            // 规格已失效、必选项缺失等属于顾客可修正的业务错误，不能伪装成依赖服务不可用。
            throw new BusinessException(CommonErrorCode.BAD_REQUEST,
                    response.getMessage() == null || response.getMessage().isBlank()
                            ? "规格选择无效，请刷新菜单后重试" : response.getMessage());
        }
        // 校验远程服务的统一响应结构，防止失败响应或空数据被继续当作有效报价使用。
        if (response == null
                || !CommonErrorCode.SUCCESS.code().equals(response.getCode())
                || response.getData() == null) {
            String message = response == null ? null : response.getMessage();
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    message == null || message.isBlank()
                            ? "商品服务暂时不可用"
                            : message
            );
        }

        ProductQuoteResponse quoteResponse = response.getData();
        // 窗口停用属于明确业务拒绝；缺少商品列表则说明核价结果不完整。
        if (!quoteResponse.isWindowActive()) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "所选窗口当前不可下单"
            );
        }
        if (quoteResponse.getProducts() == null) {
            throw new BusinessException(
                    CommonErrorCode.SERVICE_UNAVAILABLE,
                    "商品服务返回了无效的核价结果"
            );
        }
        return quoteResponse.getProducts();
    }

    /**
     * 将请求菜品和商品核价结果组装为订单明细快照。
     *
     * @param request       创建订单请求
     * @param productQuotes 商品服务核价结果
     * @return 已计算行金额的订单明细列表
     */
    private List<OrderItemDO> buildOrderItems(
            OrderCreateRequest request,
            List<ProductQuoteVO> productQuotes
    ) {
        // 按商品 ID 与规格选择键索引报价，同菜的不同规格必须读取各自的服务端价格。
        Map<String, ProductQuoteVO> quoteBySelection = new HashMap<>();
        Set<String> expectedSelections = new HashSet<>();
        for (OrderItemCreateRequest requestedItem : request.getItems()) {
            expectedSelections.add(quoteKey(requestedItem.getProductId(),
                    selectionKey(normalizedSelectedOptionIds(requestedItem))));
        }
        for (ProductQuoteVO quote : productQuotes) {
            if (quote == null
                    || quote.getProductId() == null
                    || quote.getSelectionKey() == null
                    || quote.getSelectionKey().isBlank()
                    || quote.getSelectedOptionIds() == null
                    || quote.getSelectedOptionIds().stream().anyMatch(id -> id == null || id <= 0)
                    || new HashSet<>(quote.getSelectedOptionIds()).size() != quote.getSelectedOptionIds().size()
                    || !selectionKey(quote.getSelectedOptionIds()).equals(quote.getSelectionKey())) {
                throw new BusinessException(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "商品服务返回了无效的核价结果"
                );
            }
            String key = quoteKey(quote.getProductId(), quote.getSelectionKey());
            if (!expectedSelections.contains(key) || quoteBySelection.putIfAbsent(key, quote) != null) {
                throw new BusinessException(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "商品服务返回了与请求不匹配的核价结果"
                );
            }
        }
        List<OrderItemDO> items = new ArrayList<>();
        for (OrderItemCreateRequest requestedItem : request.getItems()) {
            // 任一请求商品缺少报价都整体拒绝，不静默跳过菜品以免总金额与顾客意图不符。
            List<Long> requestedOptionIds = normalizedSelectedOptionIds(requestedItem);
            String requestedSelectionKey = selectionKey(requestedOptionIds);
            ProductQuoteVO quote = quoteBySelection.get(
                    quoteKey(requestedItem.getProductId(), requestedSelectionKey));
            if (quote == null) {
                throw new BusinessException(
                        CommonErrorCode.BAD_REQUEST,
                        "存在无法购买的菜品，请刷新菜单后重试"
                );
            }
            if (quote.getProductCode() == null
                    || quote.getProductName() == null
                    || quote.getPrice() == null
                    || quote.getPrice().signum() < 0) {
                throw new BusinessException(
                        CommonErrorCode.SERVICE_UNAVAILABLE,
                        "商品服务返回了无效的菜品信息"
                );
            }

            // 保存商品编码、名称、单价和行金额快照，使历史订单不受菜单变更影响。
            BigDecimal lineAmount = quote.getPrice()
                    .multiply(BigDecimal.valueOf(requestedItem.getQuantity()));
            OrderItemDO item = new OrderItemDO();
            item.setProductId(quote.getProductId());
            item.setProductCodeSnapshot(quote.getProductCode());
            item.setProductNameSnapshot(quote.getProductName());
            item.setUnitPriceSnapshot(quote.getPrice());
            item.setSelectionKeySnapshot(quote.getSelectionKey());
            item.setSpecificationTextSnapshot(quote.getSpecificationText() == null
                    ? "" : quote.getSpecificationText());
            // 结构化事实只接受商品服务核价结果；若协议缺失或选择键不一致，整体拒绝而不保存伪造历史。
            try {
                item.setSpecificationSelectionSnapshot(OrderSpecificationSnapshot.validate(
                        quote.getSelectionKey(), quote.getSpecificationSelectionSnapshot(), false));
            } catch (IllegalArgumentException exception) {
                throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "商品服务返回了无效的规格快照");
            }
            item.setQuantity(requestedItem.getQuantity());
            item.setLineAmount(lineAmount);
            item.setLineDiscountAmount(BigDecimal.ZERO.setScale(2));
            item.setLinePayableAmount(lineAmount.setScale(2, RoundingMode.UNNECESSARY));
            item.setCreatedAt(LocalDateTime.now());
            items.add(item);
        }
        return items;
    }

    /**
     * 组装服务端控制的订单持久化字段。
     *
     * @param userId         当前用户 ID
     * @param idempotencyKey 客户端幂等键
     * @param request        创建订单请求
     * @param requestHash    规范化请求摘要
     * @param totalAmount    服务端计算的订单总金额
     * @return 新订单持久化对象
     */
    private OrderDO buildOrder(
            Long userId,
            String idempotencyKey,
            OrderCreateRequest request,
            String requestHash,
            BigDecimal totalAmount
    ) {
        // 订单号包含时间和随机后缀；并发幂等仍依赖用户 ID 与幂等键的数据库唯一约束。
        LocalDateTime now = LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        String time = now.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String random = UUID.randomUUID()
                .toString()
                .replace("-", "")
                .substring(0, 8)
                .toUpperCase();

        OrderDO order = new OrderDO();
        order.setOrderNo("ORD" + time + random);
        order.setUserId(userId);
        order.setWindowId(request.getWindowId());
        order.setTotalAmount(totalAmount);
        order.setDiscountAmount(BigDecimal.ZERO.setScale(2));
        order.setPayableAmount(totalAmount.setScale(2, RoundingMode.UNNECESSARY));
        order.setRemark(request.getRemark());
        order.setIdempotencyKey(idempotencyKey);
        order.setRequestHash(requestHash);
        order.setStatus(INITIAL_ORDER_STATUS);
        order.setVersion(0);
        order.setCreatedAt(now);
        order.setExpiresAt(now.plusMinutes(15));
        order.setUpdatedAt(now);
        return order;
    }

    /**
     * 检查重放请求摘要并返回已保存的订单及明细。
     *
     * @param existingOrder 已有订单
     * @param requestHash   本次请求摘要
     * @return 已有订单详情
     */
    private OrderDetailVO replayOrder(
            OrderDO existingOrder,
            String requestHash
    ) {
        // 同一个幂等键只能重放相同请求；若请求摘要不同，返回冲突而不是复用旧订单。
        if (!requestHash.equals(existingOrder.getRequestHash())) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "Idempotency-Key 已用于不同的订单请求"
            );
        }
        return OrderDetailVO.from(
                existingOrder,
                orderItemMapper.selectByOrderId(existingOrder.getOrderId())
        );
    }

    /**
     * 对窗口、菜品 ID、规格选项、数量和备注生成稳定摘要；行顺序不影响请求语义。
     *
     * @param request 创建订单请求
     * @return 请求内容的 SHA-256 摘要
     */
    private String calculateRequestHash(OrderCreateRequest request) {
        try {
            // 采用 SHA-256 对参与订单语义的字段生成摘要，不将幂等键本身纳入摘要内容。
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateDigest(digest, request.getWindowId().toString());
            // 只有主动选券时才把券 ID 纳入摘要；无券请求沿用旧摘要格式，保证部署前订单仍可安全重放。
            if (request.getUserCouponId() != null) {
                updateDigest(digest, request.getUserCouponId().toString());
            }

            // 按商品及规范化规格键排序，使不同排列顺序的等价请求得到相同摘要。
            List<OrderItemCreateRequest> sortedItems = new ArrayList<>(
                    request.getItems()
            );
            sortedItems.sort(Comparator.comparing(OrderItemCreateRequest::getProductId)
                    .thenComparing(item -> selectionKey(normalizedSelectedOptionIds(item))));
            updateDigest(digest, Integer.toString(sortedItems.size()));
            for (OrderItemCreateRequest item : sortedItems) {
                updateDigest(digest, item.getProductId().toString());
                updateDigest(digest, selectionKey(normalizedSelectedOptionIds(item)));
                updateDigest(digest, item.getQuantity().toString());
            }

            // 显式写入备注存在标记，区分 null 与空字符串这两种不同输入。
            String remark = request.getRemark();
            if (remark == null) {
                digest.update((byte) 0);
            } else {
                digest.update((byte) 1);
                updateDigest(digest, remark);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            // SHA-256 是 Java 标准算法；若运行环境缺失，不降级为弱摘要，直接报告环境错误。
            throw new IllegalStateException(
                    "当前 Java 环境不支持 SHA-256",
                    exception
            );
        }
    }

    /**
     * 取得有序、无重复的规格选项 ID；空/null 按旧版无规格请求解释。
     *
     * @param item 订单行请求
     * @return 按数值升序排列的选择项 ID
     */
    private List<Long> normalizedSelectedOptionIds(OrderItemCreateRequest item) {
        List<Long> ids = item.getSelectedOptionIds();
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream().sorted().toList();
    }

    /**
     * 生成与商品服务一致的选择键，选项 ID 排序后拼接，空列表固定为 base。
     *
     * @param selectedOptionIds 规格选项 ID
     * @return 可用于区分同菜不同规格的稳定键
     */
    private String selectionKey(List<Long> selectedOptionIds) {
        if (selectedOptionIds == null || selectedOptionIds.isEmpty()) {
            return "base";
        }
        return selectedOptionIds.stream().sorted().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining("-"));
    }

    /**
     * 在当前服务内部拼接菜品 ID 和规格键，避免报价索引把不同规格混为一行。
     *
     * @param productId    商品 ID
     * @param selectionKey 规范化选择键
     * @return 唯一报价索引键
     */
    private String quoteKey(Long productId, String selectionKey) {
        return productId + ":" + selectionKey;
    }

    /**
     * 按 UTF-8 编码并使用长度前缀写入摘要，避免字段拼接歧义。
     *
     * @param digest SHA-256 摘要器
     * @param value  请求字段
     */
    private void updateDigest(MessageDigest digest, String value) {
        // 每个字段前写入 UTF-8 字节长度，避免直接拼接导致字段边界不明确。
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES)
                .putInt(bytes.length)
                .array());
        digest.update(bytes);
    }

    /**
     * 分页读取本人订单。先校验身份、筛选、大小及游标，再执行一次有界主表查询。
     * 查询不加载明细、不逐笔请求用户或店铺，不在服务内保留全部历史订单。
     */
    @Override
    public OrderPageVO pageByUserId(Long userId, String status, String cursor, int limit) {
        if (userId == null || userId <= 0 || limit < 1 || limit > 50 || status == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单分页参数不正确");
        }
        // 状态分组由服务端固定映射，不拼接客户端SQL，不把未知状态降级成全量查询。
        List<String> statuses = switch (status) {
            case "all" -> null;
            case "pending" -> List.of(OrderStatus.PENDING_PAYMENT.getLabel());
            case "active" ->
                    List.of(OrderStatus.PAID.getLabel(), OrderStatus.PREPARING.getLabel(), OrderStatus.WAITING_FOR_PICKUP.getLabel());
            case "completed" -> List.of(OrderStatus.COMPLETED.getLabel(), OrderStatus.REFUNDED.getLabel());
            case "cancelled" -> List.of(OrderStatus.CANCELLED.getLabel());
            default -> throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单筛选状态不正确");
        };
        Long beforeId = null;
        if (cursor != null) {
            // 字符串游标避免客户端额外数值计算；格式、Long溢出及归属均在查询前检查。
            if (!cursor.matches("[1-9][0-9]{0,18}")) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单游标不正确");
            }
            try {
                beforeId = Long.valueOf(cursor);
            } catch (NumberFormatException error) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单游标不正确");
            }
            if (!baseMapper.existsForUserOrder(userId, beforeId)) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "订单游标不存在");
            }
        }
        // 多取一条判断下一页；只转换limit条摘要，不把探测记录作为本页内容返回。
        List<OrderDO> rows = baseMapper.selectUserPage(userId, statuses, beforeId, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<OrderDetailVO> items = rows.stream().limit(limit).map(OrderDetailVO::from).toList();
        String nextCursor = hasMore ? Long.toString(items.getLast().getOrderId()) : null;
        return new OrderPageVO(items, nextCursor, hasMore);
    }

    /**
     * 商家订单队列的游标分页查询。
     *
     * <p>先校验参数与档口数据范围，再解析状态白名单和游标，最后执行一次有界查询。
     * 订单属私有数据，档口越权与档口不存在统一返回 404，避免通过错误码探测他人经营情况。</p>
     */
    @Override
    public OrderPageVO pageByWindow(Long operatorId, Long windowId, String status, String cursor, int limit) {
        if (operatorId == null || windowId == null || windowId <= 0
                || limit < 1 || limit > 50 || status == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单队列参数不正确");
        }
        // 档口不在操作者范围内时按不存在处理，不区分“无权限”和“档口不存在”。
        if (!dataScopeService.canAccessWindow(operatorId, windowId)) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "订单队列不存在");
        }
        // 状态分组由服务端固定映射，不拼接客户端 SQL，不把未知状态降级成全量查询。
        List<String> statuses = switch (status) {
            case "all" -> null;
            case "active" ->
                    List.of(OrderStatus.PAID.getLabel(), OrderStatus.PREPARING.getLabel(), OrderStatus.WAITING_FOR_PICKUP.getLabel());
            case "paid" -> List.of(OrderStatus.PAID.getLabel());
            case "preparing" -> List.of(OrderStatus.PREPARING.getLabel());
            case "waiting" -> List.of(OrderStatus.WAITING_FOR_PICKUP.getLabel());
            case "completed" -> List.of(OrderStatus.COMPLETED.getLabel());
            case "cancelled" -> List.of(OrderStatus.CANCELLED.getLabel(), OrderStatus.REFUNDED.getLabel());
            default -> throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单队列筛选状态不正确");
        };
        Long beforeId = null;
        if (cursor != null) {
            if (!cursor.matches("[1-9][0-9]{0,18}")) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单游标不正确");
            }
            try {
                beforeId = Long.valueOf(cursor);
            } catch (NumberFormatException error) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "订单游标不正确");
            }
            // 游标必须属于该档口，防止把其他窗口的订单号当作翻页位置。
            if (!baseMapper.existsForWindowOrder(windowId, beforeId)) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "订单游标不存在");
            }
        }
        List<OrderDO> rows = baseMapper.selectWindowPage(windowId, statuses, beforeId, limit + 1);
        boolean hasMore = rows.size() > limit;
        // 多取的一条只用于判断 hasMore，不进入响应，也不进入明细查询。
        List<OrderDO> pageRows = rows.stream().limit(limit).toList();
        // 商家出餐必须知道做什么菜，队列因此按页批量装配明细；顾客分页保持摘要口径不变。
        Map<Long, List<OrderItemDO>> itemsByOrder = loadItemsByOrder(pageRows);
        List<OrderDetailVO> orders = pageRows.stream()
                .map(row -> OrderDetailVO.from(
                        row,
                        null,
                        itemsByOrder.getOrDefault(row.getOrderId(), List.of())))
                .toList();
        String nextCursor = hasMore ? Long.toString(orders.getLast().getOrderId()) : null;
        return new OrderPageVO(orders, nextCursor, hasMore);
    }

    /**
     * 按本页订单批量装载菜品明细。
     *
     * <p>一次 {@code IN} 查询覆盖整页（服务端上限 50 条），不逐单回查，避免出餐高峰把
     * 队列页变成 N+1。空页直接返回空映射，不生成非法 SQL。明细来自订单快照，
     * 只用于展示菜品与份数，不参与金额重算。</p>
     *
     * @param orders 本页订单，可为空
     * @return 订单主键到明细列表的映射；无明细的订单不出现在映射中
     */
    private Map<Long, List<OrderItemDO>> loadItemsByOrder(List<OrderDO> orders) {
        if (orders.isEmpty()) {
            return Map.of();
        }
        List<Long> orderIds = orders.stream().map(OrderDO::getOrderId).toList();
        List<OrderItemDO> rows = orderItemMapper.selectByOrderIds(orderIds);
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<OrderItemDO>> grouped = new HashMap<>();
        for (OrderItemDO row : rows) {
            grouped.computeIfAbsent(row.getOrderId(), key -> new ArrayList<>()).add(row);
        }
        return grouped;
    }
}
