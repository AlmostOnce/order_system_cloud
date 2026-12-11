package com.hbue.ordering.cart.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.cart.config.CartProperties;
import com.hbue.ordering.cart.dto.request.CartSubmittedItemRequest;
import com.hbue.ordering.cart.error.CartErrorCode;
import com.hbue.ordering.cart.model.CartItemDO;
import com.hbue.ordering.cart.model.CartSelectionKey;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

import java.util.*;

/**
 * 购物车 Redis 持久化访问层，只负责存取与原子修改，不调用商品服务。
 *
 * <p>业务专用 Lua 保留在购物车模块，避免把购物车规则混入 common-redis。读取使用
 * HGETALL 取得单个用户的一致快照；修改在一个脚本中完成检查、写入与 TTL 续期。</p>
 *
 * @author order-system
 * @date 2026-10-17
 */
@Repository
public class CartRedisRepository {
    /**
     * Redis 错误仅在持久化边界记录，不记录 Token 或请求密码。
     */
    private static final Logger log = LoggerFactory.getLogger(CartRedisRepository.class);
    /**
     * 脚本返回：目标条目不存在。
     */
    private static final long MISSING = -1;
    /**
     * 脚本返回：新增菜品会超过购物车容量。
     */
    private static final long CAPACITY_EXCEEDED = -2;
    /**
     * 脚本返回：最终数量超过单项限制。
     */
    private static final long QUANTITY_EXCEEDED = -3;
    /**
     * 脚本返回：保存的数据不符合预期结构。
     */
    private static final long CORRUPT = -4;
    /**
     * 普通购物车增删改使用同一段单 Key 原子脚本；下单清理使用独立比较删除脚本。
     */
    private static final DefaultRedisScript<Long> MUTATE_SCRIPT = mutationScript();
    /**
     * 提交快照清理脚本，版本比较与删除位于同一 Redis 原子操作。
     */
    private static final DefaultRedisScript<Long> CLEANUP_SCRIPT = cleanupScript();
    /**
     * 再来一单的整窗替换脚本：删除本窗口旧行与写入新行在同一脚本内完成。
     */
    private static final DefaultRedisScript<Long> REPLACE_SCRIPT = replaceScript();
    /**
     * 替换脚本返回：删除后总行数超过种类上限。
     */
    private static final long REPLACE_CAPACITY_EXCEEDED = -2L;
    /**
     * 替换脚本返回：某行数量超过单项上限。
     */
    private static final long REPLACE_QUANTITY_EXCEEDED = -3L;
    /**
     * 替换脚本返回：目标窗口存在结构损坏的既有行。
     */
    private static final long REPLACE_CORRUPT = -4L;
    /**
     * 替换脚本返回：本次请求内出现同菜同规格重复行。
     */
    private static final long REPLACE_DUPLICATE_ROW = -5L;
    /**
     * 替换脚本返回：参数不合法（窗口或行字段非法）。
     */
    private static final long REPLACE_INVALID_ARGUMENT = -6L;
    /**
     * 同步 Redis 模板，只在 Servlet 请求线程执行。
     */
    private final RedisOperationsService redis;
    /**
     * JSON 反序列化组件，与 HTTP 响应使用相同的数字类型约定。
     */
    private final ObjectMapper objectMapper;
    /**
     * 购物车命名空间、容量与过期配置。
     */
    private final CartProperties properties;

    /**
     * 创建购物车存储访问组件。
     *
     * @param redis        公共 Redis 操作组件
     * @param objectMapper JSON 反序列化组件
     * @param properties   购物车存储约束
     */
    public CartRedisRepository(RedisOperationsService redis, ObjectMapper objectMapper, CartProperties properties) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    /**
     * 读取并按窗口、菜品 ID 排序，读取不续期。
     *
     * @param userId 当前用户 ID
     * @return 所有保存的条目，缺少 Key 时为空列表
     * @throws BusinessException Redis 故障或数据无法解析时返回 503
     */
    public List<CartItemDO> findAll(Long userId) {
        try {
            Map<Object, Object> values = redis.getHashValues(key(userId));
            List<CartItemDO> items = new ArrayList<>();
            for (Map.Entry<Object, Object> entry : values.entrySet()) {
                CartItemDO item = objectMapper.readValue(entry.getValue().toString(), CartItemDO.class);
                // 老 JSON 没有规格字段时绑定到 base；新 Field 和 JSON 必须同时标识同一规格行。
                if (item != null) {
                    item.setSelectionKey(CartSelectionKey.normalize(item.getSelectionKey()));
                    if (item.getSpecificationTextSnapshot() == null) {
                        item.setSpecificationTextSnapshot("");
                    }
                }
                // 校验 Field 与内容一致，避免坏数据被当成其它窗口、菜品或规格展示。
                if (item == null || item.getWindowId() == null || item.getWindowId() < 1
                        || item.getProductId() == null || item.getProductId() < 1
                        || item.getQuantity() == null || item.getQuantity() < 1 || item.getChecked() == null
                        || item.getRevision() == null || item.getRevision().isBlank()
                        || !field(item.getWindowId(), item.getProductId(), item.getSelectionKey()).equals(entry.getKey())) {
                    throw unavailable("购物车数据异常，请稍后重试");
                }
                items.add(item);
            }
            items.sort(Comparator.comparing(CartItemDO::getWindowId).thenComparing(CartItemDO::getProductId)
                    .thenComparing(CartItemDO::getSelectionKey));
            return items;
        } catch (DataAccessException | JsonProcessingException exception) {
            log.error("读取购物车失败，userId={}", userId, exception);
            throw unavailable("购物车暂时不可用，请稍后重试");
        } catch (IllegalArgumentException exception) {
            // Redis 中的规格键不符合规范时按损坏数据处理，不能把异常冒泡成 500。
            log.error("购物车规格键损坏，userId={}", userId, exception);
            throw unavailable("购物车数据异常，请稍后重试");
        }
    }

    /**
     * 原子加入菜品，并从商品事实来源保存展示快照。
     *
     * @param userId      当前用户 ID
     * @param windowId    窗口 ID
     * @param productId   菜品 ID
     * @param quantity    本次增加数量
     * @param productName 商品服务确认的名称
     * @param productCode 商品服务确认的编码
     * @throws BusinessException 数量或容量超限时返回 400，Redis 故障时返回 503
     */
    public void add(Long userId, Long windowId, Long productId, int quantity, String productName, String productCode) {
        add(userId, windowId, productId, CartSelectionKey.BASE, quantity, productName, productCode, "");
    }

    /**
     * 加入指定规格行；同菜不同规格落入不同 Hash Field，名称、编码和规格文字来自商品服务。
     *
     * @param userId            当前顾客
     * @param windowId          窗口编号
     * @param productId         菜品编号
     * @param selectionKey      商品服务核价返回的规范规格键
     * @param quantity          本次新增数量
     * @param productName       已核验商品名称
     * @param productCode       已核验商品编码
     * @param specificationText 已核验规格展示文字
     */
    public void add(Long userId, Long windowId, Long productId, String selectionKey, int quantity,
                    String productName, String productCode, String specificationText) {
        mutate(userId, windowId, productId, selectionKey, "add", String.valueOf(quantity),
                productName, productCode, specificationText);
    }

    /**
     * 设置已有条目的目标数量；脚本保留其它字段，避免覆盖并发勾选。
     *
     * @param userId    当前用户 ID
     * @param windowId  窗口 ID
     * @param productId 菜品 ID
     * @param quantity  目标数量
     */
    public void updateQuantity(Long userId, Long windowId, Long productId, int quantity) {
        updateQuantity(userId, windowId, productId, CartSelectionKey.BASE, quantity);
    }

    /**
     * 设置指定规格行数量；旧接口重载只会修改 base 行。
     */
    public void updateQuantity(Long userId, Long windowId, Long productId, String selectionKey, int quantity) {
        mutate(userId, windowId, productId, selectionKey, "quantity", String.valueOf(quantity), "", "", "");
    }

    /**
     * 更新已有条目的勾选状态，保留同时提交的数量变更。
     *
     * @param userId    当前用户 ID
     * @param windowId  窗口 ID
     * @param productId 菜品 ID
     * @param checked   目标勾选状态
     */
    public void updateChecked(Long userId, Long windowId, Long productId, boolean checked) {
        updateChecked(userId, windowId, productId, CartSelectionKey.BASE, checked);
    }

    /**
     * 更新指定规格行勾选状态；旧接口重载只会修改 base 行。
     */
    public void updateChecked(Long userId, Long windowId, Long productId, String selectionKey, boolean checked) {
        mutate(userId, windowId, productId, selectionKey, "checked", String.valueOf(checked), "", "", "");
    }

    /**
     * 幂等删除单项，最后一项被移除时 Redis 会自动删除空 Hash。
     *
     * @param userId    当前用户 ID
     * @param windowId  窗口 ID
     * @param productId 菜品 ID
     */
    public void remove(Long userId, Long windowId, Long productId) {
        remove(userId, windowId, productId, CartSelectionKey.BASE);
    }

    /**
     * 删除指定规格行，不会触碰同一菜品的其它规格。
     */
    public void remove(Long userId, Long windowId, Long productId, String selectionKey) {
        mutate(userId, windowId, productId, selectionKey, "remove", "", "", "", "");
    }

    /**
     * 只清空指定窗口，不影响同一用户其它窗口及其它用户。
     *
     * @param userId   当前用户 ID
     * @param windowId 窗口 ID
     */
    public void clearWindow(Long userId, Long windowId) {
        mutate(userId, windowId, 0L, CartSelectionKey.BASE, "clearWindow", "", "", "", "");
    }

    /**
     * 按原始版本、数量及勾选状态删除已购买条目；缺少或变更条目跳过且不续期。
     * 调用前由 Service 验证订单归属、实际明细和快照参数。
     *
     * @param userId    当前顾客 ID
     * @param windowId  本次订单窗口
     * @param submitted 下单前保存的完整购买快照
     * @return 实际删除条目数；重复清理或全部发生变化时为零
     */
    public long removeSubmitted(Long userId, Long windowId, List<CartSubmittedItemRequest> submitted) {
        try {
            List<Map<String, Object>> snapshots = new ArrayList<>();
            for (CartSubmittedItemRequest item : submitted) {
                // ID 明确编码成字符串，避免 Lua cjson 将 BIGINT 转成双精度数丢失精度。
                snapshots.add(Map.of("productId", item.productId().toString(),
                        "quantity", item.quantity(), "revision", item.revision(),
                        "selectionKey", CartSelectionKey.normalize(item.selectionKey())));
            }
            Long removed = redis.executeScript(CLEANUP_SCRIPT, List.of(key(userId)), windowId.toString(),
                    objectMapper.writeValueAsString(snapshots));
            if (removed == null || removed < 0 || removed > submitted.size()) {
                throw unavailable("购物车清理状态无法确认，请保留原始快照重试");
            }
            return removed;
        } catch (DataAccessException | JsonProcessingException exception) {
            log.error("清理已下单购物车失败，userId={}", userId, exception);
            throw unavailable("购物车暂时无法清理，请保留原始快照重试，不要重复下单");
        }
    }

    /**
     * 加载独立的安全清理脚本，不影响普通增删改查的语义。
     *
     * @return 返回删除数量或错误标识的 Redis 脚本
     */
    private static DefaultRedisScript<Long> cleanupScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/cart-cleanup.lua"));
        script.setResultType(Long.class);
        return script;
    }

    /**
     * 执行单用户原子修改并转换脚本返回码。
     *
     * @param userId    当前用户 ID
     * @param windowId  窗口 ID
     * @param productId 菜品 ID，清空窗口时为占位值零
     * @param action    Lua 中的操作类型
     * @param value     数量或勾选状态
     * @param name      名称快照，非添加操作时为空
     * @param code      编码快照，非添加操作时为空
     * @throws BusinessException 业务约束拒绝或 Redis 不可用时抛出
     */
    private void mutate(Long userId, Long windowId, Long productId, String selectionKey, String action,
                        String value, String name, String code, String specificationText) {
        try {
            String normalizedSelectionKey = CartSelectionKey.normalize(selectionKey);
            // UUID 每次重新生成，后续删除重建也不会出现旧版本被误认为新版本的情况。
            Long result = redis.executeScript(MUTATE_SCRIPT, List.of(key(userId)), action,
                    field(windowId, productId, normalizedSelectionKey), windowId.toString(), productId.toString(),
                    normalizedSelectionKey, value, UUID.randomUUID().toString(), name, code, specificationText,
                    String.valueOf(properties.maxItems()), String.valueOf(properties.maxQuantity()),
                    String.valueOf(properties.timeToLive().toMillis()));
            if (result == null || result == CORRUPT) {
                throw unavailable("购物车数据状态无法确认，请稍后重试");
            }
            if (result == MISSING) {
                throw new BusinessException(CartErrorCode.ITEM_NOT_FOUND);
            }
            if (result == CAPACITY_EXCEEDED) {
                throw new BusinessException(CartErrorCode.CART_FULL);
            }
            if (result == QUANTITY_EXCEEDED) {
                throw new BusinessException(CartErrorCode.QUANTITY_EXCEEDED);
            }
        } catch (DataAccessException exception) {
            log.error("修改购物车失败，userId={}", userId, exception);
            throw unavailable("购物车暂时不可用，请稍后重试");
        }
    }

    /**
     * 用给定行整体替换某个窗口的购物车内容（再来一单）。
     *
     * <p>语义是替换，不是追加：脚本先删除该窗口前缀的全部旧行，再写入新行。
     * 删除与写入在同一段 Lua 内完成，因此不存在"车是空的"可见中间态；
     * 任何一行参数非法、或既有行结构损坏时整批不生效，旧车保持原样。</p>
     *
     * <p>容量判定按"现有总行数 - 将删除行数 + 新增行数"计算。这里不能用
     * {@code HLEN >= maxItems} 直接判定：HLEN 统计的是该用户所有窗口的行，
     * 直接用会把其他窗口的菜算进本窗口配额，导致误报"种类已满"。</p>
     *
     * <p>每行写入时 {@code checked=true}：替换语义下这些行是新写入的，
     * 必须参与结算，不能继承任何旧勾选状态（旧行已被删除，也无从继承）。</p>
     *
     * @param userId   当前顾客 ID
     * @param windowId 订单所属窗口，只替换该窗口分区
     * @param rows     本次要写入的行；数量、规格键由调用方按商品服务结论填好
     * @throws BusinessException 数量或容量超限返回 400、数据损坏或 Redis 故障返回 503
     */
    public void replaceWindow(Long userId, Long windowId, List<CartItemDO> rows) {
        if (windowId == null || windowId < 1) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "窗口编号无效");
        }
        List<Object> args = new ArrayList<>();
        args.add(windowId.toString());
        args.add(String.valueOf(properties.timeToLive().toMillis()));
        args.add(String.valueOf(properties.maxItems()));
        args.add(String.valueOf(properties.maxQuantity()));
        args.add(String.valueOf(rows.size()));
        for (CartItemDO row : rows) {
            String normalizedSelectionKey = CartSelectionKey.normalize(row.getSelectionKey());
            // 每行独立版本号：任何后续删除重建都会产生新的 revision，旧的清理快照无法匹配到新行。
            args.add(row.getProductId().toString());
            args.add(normalizedSelectionKey);
            args.add(String.valueOf(row.getQuantity()));
            args.add(UUID.randomUUID().toString());
            args.add(row.getProductNameSnapshot() == null ? "" : row.getProductNameSnapshot());
            args.add(row.getProductCodeSnapshot() == null ? "" : row.getProductCodeSnapshot());
            args.add(row.getSpecificationTextSnapshot() == null ? "" : row.getSpecificationTextSnapshot());
        }
        try {
            Long result = redis.executeScript(REPLACE_SCRIPT, List.of(key(userId)), args.toArray());
            if (result == null || result == REPLACE_CORRUPT) {
                throw unavailable("购物车数据状态无法确认，请稍后重试");
            }
            if (result == REPLACE_CAPACITY_EXCEEDED) {
                throw new BusinessException(CartErrorCode.CART_FULL);
            }
            if (result == REPLACE_QUANTITY_EXCEEDED) {
                throw new BusinessException(CartErrorCode.QUANTITY_EXCEEDED);
            }
            if (result == REPLACE_DUPLICATE_ROW || result == REPLACE_INVALID_ARGUMENT) {
                throw new BusinessException(CommonErrorCode.BAD_REQUEST, "购物车替换请求无效，请稍后重试");
            }
        } catch (DataAccessException exception) {
            log.error("替换购物车失败，userId={}", userId, exception);
            throw unavailable("购物车暂时不可用，请稍后重试");
        }
    }

    /**
     * 从类路径加载整窗替换脚本。
     *
     * @return 替换脚本，返回 1 或负错误码
     */
    private static DefaultRedisScript<Long> replaceScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/cart-replace-window.lua"));
        script.setResultType(Long.class);
        return script;
    }

    /**
     * 生成用户隔离的 Redis Key，阻止空身份落入共享 Key。
     *
     * @param userId 当前用户 ID
     * @return 配置前缀与用户 ID 组成的 Key
     */
    private String key(Long userId) {
        if (userId == null || userId < 1) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录用户身份无效");
        }
        return properties.keyPrefix() + userId;
    }

    /**
     * 构造单用户 Hash 内的菜品唯一标识。
     *
     * @param windowId     窗口 ID
     * @param productId    菜品 ID
     * @param selectionKey 规格组合键；base 保持旧版 Field 格式
     * @return base 为 window:product，规格行追加 :selectionKey
     */
    private String field(Long windowId, Long productId, String selectionKey) {
        String baseField = windowId + ":" + productId;
        String normalizedSelectionKey = CartSelectionKey.normalize(selectionKey);
        return CartSelectionKey.BASE.equals(normalizedSelectionKey)
                ? baseField : baseField + ":" + normalizedSelectionKey;
    }

    /**
     * 从类路径加载脚本，Spring Data Redis 自动管理脚本 SHA 与 EVALSHA 回退。
     *
     * @return 购物车写入脚本
     */
    private static DefaultRedisScript<Long> mutationScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("redis/cart-mutate.lua"));
        script.setResultType(Long.class);
        return script;
    }

    /**
     * 构造基础设施不可用响应，不将内部 Redis 信息暴露给客户端。
     *
     * @param message 面向客户端的提示
     * @return HTTP 503 对应业务异常
     */
    private BusinessException unavailable(String message) {
        return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, message);
    }
}
