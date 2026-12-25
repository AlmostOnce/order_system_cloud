package com.hbue.ordering.search.service;

import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.search.vo.ProductSearchPageVO;
import com.hbue.ordering.search.vo.ProductSearchResultVO;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 菜品搜索业务边界，供 HTTP 控制器和消息消费者共同调用。
 */
public interface ProductSearchService {
    ProductSearchPageVO search(String keyword, Long restaurantId, Long windowId, Long categoryId, int page, int size);

    /**
     * 按关键词与可选检索意图召回候选池。
     *
     * <p>与 {@link #search} 的区别是：这里不做分页，只按传入的池大小取回候选，
     * 供混合检索与向量路做 RRF 融合后再分页。意图中的价格区间与口味标签会作为
     * 过滤条件下推到 ES；意图为空时等价于普通关键词检索。</p>
     *
     * <p>返回的是索引中的快照数据，可能滞后于商品当前状态；需要实时价格与可售状态时
     * 必须再回查商品服务。</p>
     *
     * @param keyword      主查询词
     * @param intent       检索意图，可为空
     * @param restaurantId 餐厅范围，可为空
     * @param windowId     窗口范围，可为空
     * @param categoryId   分类范围，可为空
     * @param poolSize     候选池大小
     * @return 按相关性排序的候选列表
     */
    List<ProductSearchResultVO> searchCandidates(String keyword, SearchIntent intent, Long restaurantId,
                                                 Long windowId, Long categoryId, int poolSize);

    /**
     * 检测给定口味标签在当前搜索索引中的覆盖情况。
     *
     * <p>背景：口味硬过滤依赖索引文档的 {@code tasteTags} 字段，而规格数据并不保证每个
     * 口味维度都有映射来源（例如当前规格组无法推导出任何 {@code FLAVOR:*} 标签，索引中
     * 这些标签覆盖为 0）。若仍按硬过滤下推，候选池会被直接清空。调用方据此把无覆盖标签
     * 降级为软排序（仅影响打分），并在实时回查阶段同步跳过，避免误杀全部结果。</p>
     *
     * <p>实现约束：只检查标签是否存在任意索引文档中（全局覆盖，不按当前窗口/餐厅缩小范围），
     * 以免把「该窗口确实没有符合菜品」误判为无覆盖；空集合不访问 ES；探测失败时返回空集合
     * （全部按无覆盖降级），探测失败绝不能阻断检索主链路。</p>
     *
     * @param tasteTags 需要检测的包含类口味标签（如 {@code SPICE:NONE}），可为空
     * @return 索引中确有文档覆盖的标签子集，永不为 null
     */
    Set<String> resolveCoveredTasteTags(Collection<String> tasteTags);

    /**
     * 判断窗口在当前索引中是否仍有可售菜品。
     *
     * <p>用于校验模型抽取出的窗口编号：编号不存在时丢弃该过滤条件，而不是让整次搜索
     * 命中为空。窗口当前没有可售菜品时同样视为不存在，因为按它过滤本来也不会有结果。</p>
     *
     * @param windowId 窗口编号
     * @return 存在可售菜品时返回 true
     */
    boolean existsSearchableWindow(Long windowId);

    /**
     * 判断分类在当前索引中是否仍有可售菜品。
     *
     * <p>语义与 {@link #existsSearchableWindow(Long)} 一致，用于校验模型抽取出的分类编号。</p>
     *
     * @param categoryId 分类编号
     * @return 存在可售菜品时返回 true
     */
    boolean existsSearchableCategory(Long categoryId);

    /**
     * 按输入前缀返回菜名联想候选。
     *
     * <p>只做「输入中」的轻量前缀查询，不返回菜品详情，也不参与搜索意图采集；
     * 结果可能被缓存或限频降级为空列表，调用方不能把它当作「不存在该菜品」的结论。</p>
     *
     * @param keyword  用户当前输入的原始文案，允许首尾空白，内部会 trim
     * @param limit    期望返回的候选数量，取值会被收敛到 1～20
     * @param userUuid 当前登录用户的公开 UUID，仅用于限频计数；为空时按匿名维度计数
     * @return 去重后的菜名列表；命中限频或 Redis 异常时返回空列表，ES 查询本身失败仍按服务统一错误处理
     */
    List<String> suggest(String keyword, int limit, String userUuid);

    void refreshWindow(Long windowId);

    void refreshProduct(Long windowId, Long productId);

    int rebuildAll();

    /**
     * 将商品服务中现有窗口的菜品同步到搜索索引。
     *
     * @return 已同步的窗口数量
     */
    int synchronizeExistingWindows();

    /**
     * 对比商品快照和搜索索引，修复不一致的菜品，返回修复数量。
     */
    int reconcile();
}
