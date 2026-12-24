package com.hbue.ordering.product.service.impl;

import com.hbue.ordering.product.mapper.DiningWindowMapper;
import com.hbue.ordering.product.mapper.ProductCategoryMapper;
import com.hbue.ordering.product.mapper.ProductMapper;
import com.hbue.ordering.product.mapper.RestaurantMapper;
import com.hbue.ordering.product.model.DiningWindowDO;
import com.hbue.ordering.product.model.ProductCategoryDO;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.model.RestaurantDO;
import com.hbue.ordering.product.service.ProductSpecificationService;
import com.hbue.ordering.product.vo.ProductSpecificationGroupVO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

/**
 * 验证单菜品快照的上下架与关联状态，防止错误保留搜索结果。
 */
class ProductSearchSourceServiceImplTest {
    private final DiningWindowMapper windows = mock(DiningWindowMapper.class);
    private final ProductMapper products = mock(ProductMapper.class);
    private final ProductCategoryMapper categories = mock(ProductCategoryMapper.class);
    private final RestaurantMapper restaurants = mock(RestaurantMapper.class);
    private final ProductSpecificationService specifications = mock(ProductSpecificationService.class);
    private final ProductSearchSourceServiceImpl service =
            new ProductSearchSourceServiceImpl(windows, products, categories, restaurants, specifications);

    @Test
    void returnsSingleCurrentProductWhenAllParentsAreEnabled() {
        ProductDO product = new ProductDO();
        product.setProductId(7L);
        product.setWindowId(2L);
        product.setCategoryId(4L);
        product.setSaleStatus(1);
        product.setProductName("鸡肉饭");
        product.setPrice(new BigDecimal("18.00"));
        DiningWindowDO window = new DiningWindowDO();
        window.setWindowId(2L);
        window.setRestaurantId(3L);
        window.setWindowName("窗口");
        window.setStatus(1);
        RestaurantDO restaurant = new RestaurantDO();
        restaurant.setRestaurantId(3L);
        restaurant.setRestaurantName("食堂");
        restaurant.setStatus(1);
        ProductCategoryDO category = new ProductCategoryDO();
        category.setCategoryId(4L);
        category.setWindowId(2L);
        category.setCategoryName("盖饭");
        category.setStatus(1);
        when(products.selectById(7L)).thenReturn(product);
        when(windows.selectById(2L)).thenReturn(window);
        when(restaurants.selectById(3L)).thenReturn(restaurant);
        when(categories.selectById(4L)).thenReturn(category);
        when(specifications.loadActive(List.of(7L))).thenReturn(Map.of(7L, List.of(
                new ProductSpecificationGroupVO(1L, "辣度", true, 1, List.of(
                        new ProductSpecificationGroupVO.Option(11L, "不辣", BigDecimal.ZERO, 1))),
                new ProductSpecificationGroupVO(2L, "口味", false, 2, List.of(
                        new ProductSpecificationGroupVO.Option(21L, "清淡", BigDecimal.ZERO, 1),
                        new ProductSpecificationGroupVO.Option(22L, "老板自创神秘味", BigDecimal.ZERO, 2))))));

        var result = service.document(2L, 7L);
        assertEquals(1, result.size());
        assertEquals("鸡肉饭", result.getFirst().productName());
        assertEquals("盖饭", result.getFirst().categoryName());
        // 已知口味别名归一化为受控编码，未收录自由文本被忽略，列表保持规格原顺序。
        assertEquals(List.of("SPICE:NONE", "FLAVOR:LIGHT"), result.getFirst().tasteTags());
        // 辣度组只有一个「不辣」选项，无法避开，计入固定口味；口味组存在未识别选项，不产生固定口味。
        assertEquals(List.of("SPICE:NONE"), result.getFirst().mandatoryTasteTags());
    }

    @Test
    void mandatoryTasteTagsOnlyContainFixedGroupTags() {
        ProductDO product = new ProductDO();
        product.setProductId(8L);
        product.setWindowId(2L);
        product.setSaleStatus(1);
        product.setProductName("香辣鸡腿");
        product.setPrice(new BigDecimal("16.00"));
        DiningWindowDO window = new DiningWindowDO();
        window.setWindowId(2L);
        window.setRestaurantId(3L);
        window.setStatus(1);
        RestaurantDO restaurant = new RestaurantDO();
        restaurant.setRestaurantId(3L);
        restaurant.setStatus(1);
        when(products.selectById(8L)).thenReturn(product);
        when(windows.selectById(2L)).thenReturn(window);
        when(restaurants.selectById(3L)).thenReturn(restaurant);
        when(specifications.loadActive(List.of(8L))).thenReturn(Map.of(8L, List.of(
                // 特辣与爆辣都归一化为 SPICE:HOT：整组无法避开辣味，计入固定口味。
                new ProductSpecificationGroupVO(1L, "辣度", true, 1, List.of(
                        new ProductSpecificationGroupVO.Option(11L, "特辣", BigDecimal.ZERO, 1),
                        new ProductSpecificationGroupVO.Option(12L, "爆辣", BigDecimal.ZERO, 2))),
                // 不辣与中辣映射到不同标签：可调辣度，不产生固定口味。
                new ProductSpecificationGroupVO(2L, "辣度", false, 2, List.of(
                        new ProductSpecificationGroupVO.Option(21L, "不辣", BigDecimal.ZERO, 1),
                        new ProductSpecificationGroupVO.Option(22L, "中辣", BigDecimal.ZERO, 2))))));

        var result = service.document(2L, 8L);

        assertEquals(List.of("SPICE:HOT", "SPICE:NONE", "SPICE:MEDIUM"), result.getFirst().tasteTags());
        assertEquals(List.of("SPICE:HOT"), result.getFirst().mandatoryTasteTags());
    }

    @Test
    void returnsEmptyForAnOffSaleProductWithoutLoadingParents() {
        ProductDO product = new ProductDO();
        product.setProductId(7L);
        product.setWindowId(2L);
        product.setSaleStatus(0);
        when(products.selectById(7L)).thenReturn(product);

        assertTrue(service.document(2L, 7L).isEmpty());
        verifyNoInteractions(windows, restaurants, categories, specifications);
    }
}
