package com.hbue.ordering.product.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hbue.ordering.common.web.media.FileReferences;
import com.hbue.ordering.product.api.dto.ProductSearchDocument;
import com.hbue.ordering.product.api.support.TasteTagVocabulary;
import com.hbue.ordering.product.mapper.DiningWindowMapper;
import com.hbue.ordering.product.mapper.ProductCategoryMapper;
import com.hbue.ordering.product.mapper.ProductMapper;
import com.hbue.ordering.product.mapper.RestaurantMapper;
import com.hbue.ordering.product.model.DiningWindowDO;
import com.hbue.ordering.product.model.ProductCategoryDO;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.model.RestaurantDO;
import com.hbue.ordering.product.service.ProductSearchSourceService;
import com.hbue.ordering.product.service.ProductSpecificationService;
import com.hbue.ordering.product.vo.ProductSpecificationGroupVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 从商品主库构造搜索服务可消费的当前菜单快照。
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 */
@Service
@Transactional(readOnly = true)
public class ProductSearchSourceServiceImpl
        extends ServiceImpl<ProductMapper, ProductDO>
        implements ProductSearchSourceService {
    private final DiningWindowMapper windows;
    private final ProductMapper products;
    private final ProductCategoryMapper categories;
    private final RestaurantMapper restaurants;
    /**
     * 启用规格读取服务；用于把菜品规格选项按共享词表保守归一化为搜索口味标签。
     *
     * <p>快照接口只读，规格停用或缺失不会让菜品不可售；这里仅影响口味标签字段，
     * 不改变上下架与窗口/餐厅可用性判断。</p>
     */
    private final ProductSpecificationService specifications;

    public ProductSearchSourceServiceImpl(DiningWindowMapper windows, ProductMapper products,
                                          ProductCategoryMapper categories, RestaurantMapper restaurants,
                                          ProductSpecificationService specifications) {
        this.windows = windows;
        this.products = products;
        this.categories = categories;
        this.restaurants = restaurants;
        this.specifications = specifications;
    }

    public List<Long> searchableWindowIds() {
        List<RestaurantDO> activeRestaurants = restaurants.selectList(new QueryWrapper<RestaurantDO>().eq("status", 1));
        if (activeRestaurants.isEmpty()) return List.of();
        Set<Long> restaurantIds = activeRestaurants.stream().map(RestaurantDO::getRestaurantId).collect(Collectors.toSet());
        return windows.selectList(new QueryWrapper<DiningWindowDO>().eq("status", 1).in("restaurant_id", restaurantIds)
                        .orderByAsc("restaurant_id", "sort_order", "window_id"))
                .stream().map(DiningWindowDO::getWindowId).toList();
    }

    /**
     * 读取单个可售菜品；不存在或不再可售时返回空列表，供搜索服务删除文档。
     */
    public List<ProductSearchDocument> document(Long windowId, Long productId) {
        ProductDO product = products.selectById(productId);
        if (product == null || !windowId.equals(product.getWindowId()) || !Integer.valueOf(1).equals(product.getSaleStatus())) {
            return List.of();
        }
        DiningWindowDO window = windows.selectById(windowId);
        if (window == null || !Integer.valueOf(1).equals(window.getStatus())) return List.of();
        RestaurantDO restaurant = restaurants.selectById(window.getRestaurantId());
        if (restaurant == null || !Integer.valueOf(1).equals(restaurant.getStatus())) return List.of();
        ProductCategoryDO category = product.getCategoryId() == null ? null : categories.selectById(product.getCategoryId());
        if (product.getCategoryId() != null && (category == null
                || !windowId.equals(category.getWindowId()) || !Integer.valueOf(1).equals(category.getStatus()))) {
            return List.of();
        }
        // 单菜品快照同样读取启用规格，保证变更事件刷新出的 ES 文档与全量重建结果一致。
        Map<Long, List<ProductSpecificationGroupVO>> specs =
                specifications.loadActive(List.of(product.getProductId()));
        List<String> tasteTags = normalizeTasteTags(specs.getOrDefault(product.getProductId(), List.of()));
        return List.of(new ProductSearchDocument(product.getProductId(), product.getCategoryId(), windowId,
                restaurant.getRestaurantId(), restaurant.getRestaurantName(), restaurant.getLocation(),
                window.getWindowName(), category == null ? null : category.getCategoryName(), product.getProductName(),
                product.getDescription(), FileReferences.url(product.getImageFileKey()), product.getPrice(),
                product.getSortOrder(), tasteTags));
    }

    public List<ProductSearchDocument> documents(Long windowId) {
        DiningWindowDO window = windows.selectById(windowId);
        if (window == null || !Integer.valueOf(1).equals(window.getStatus())) return List.of();
        RestaurantDO restaurant = restaurants.selectById(window.getRestaurantId());
        if (restaurant == null || !Integer.valueOf(1).equals(restaurant.getStatus())) return List.of();
        List<ProductCategoryDO> enabledCategories = categories.selectList(new QueryWrapper<ProductCategoryDO>()
                .eq("window_id", windowId).eq("status", 1));
        Map<Long, ProductCategoryDO> categoryById = enabledCategories.stream()
                .collect(Collectors.toMap(ProductCategoryDO::getCategoryId, c -> c));
        List<ProductDO> eligibleProducts = products.selectList(new QueryWrapper<ProductDO>()
                        .eq("window_id", windowId).eq("sale_status", 1)
                        .orderByAsc("category_id", "sort_order", "product_id")).stream()
                .filter(p -> p.getCategoryId() == null || categoryById.containsKey(p.getCategoryId()))
                .toList();
        if (eligibleProducts.isEmpty()) {
            return List.of();
        }
        // 批量读取启用规格，避免为一个窗口内每道菜逐条查询造成 N+1；空集合由服务层直接返回空映射。
        List<Long> productIds = eligibleProducts.stream().map(ProductDO::getProductId).toList();
        Map<Long, List<ProductSpecificationGroupVO>> specsByProduct = specifications.loadActive(productIds);
        return eligibleProducts.stream()
                .map(p -> new ProductSearchDocument(p.getProductId(), p.getCategoryId(), windowId,
                        restaurant.getRestaurantId(), restaurant.getRestaurantName(), restaurant.getLocation(),
                        window.getWindowName(),
                        p.getCategoryId() == null ? null : categoryById.get(p.getCategoryId()).getCategoryName(),
                        p.getProductName(), p.getDescription(), FileReferences.url(p.getImageFileKey()),
                        p.getPrice(), p.getSortOrder(),
                        normalizeTasteTags(specsByProduct.getOrDefault(p.getProductId(), List.of()))))
                .toList();
    }

    /**
     * 把启用规格组与选项按共享受控词表归一化为口味标签。
     *
     * <p>只保留 {@link TasteTagVocabulary#normalize(String, String)} 明确识别的编码，
     * 未知自由文本静默忽略；使用 {@link LinkedHashSet} 保持规格组与选项原有顺序并去重，
     * 结果不可变以便安全放入跨服务传输的搜索快照。</p>
     *
     * @param groups 某道菜的启用规格组，可为空
     * @return 去重后的受控口味编码列表；无有效标签时返回空列表
     */
    private List<String> normalizeTasteTags(List<ProductSpecificationGroupVO> groups) {
        if (groups == null || groups.isEmpty()) {
            return List.of();
        }
        Set<String> tags = new LinkedHashSet<>();
        for (ProductSpecificationGroupVO group : groups) {
            if (group == null || group.getOptions() == null) {
                continue;
            }
            for (ProductSpecificationGroupVO.Option option : group.getOptions()) {
                if (option == null) {
                    continue;
                }
                String tag = TasteTagVocabulary.normalize(group.getName(), option.getName());
                if (tag != null) {
                    tags.add(tag);
                }
            }
        }
        return tags.isEmpty() ? List.of() : List.copyOf(tags);
    }
}
