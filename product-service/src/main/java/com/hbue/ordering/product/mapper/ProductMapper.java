package com.hbue.ordering.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.product.model.ProductDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/**
 * 菜品表的数据访问接口。
 *
 * <p>继承 MyBatis-Plus 的基础 CRUD 能力，负责商品持久化查询和更新；
 * 菜品售卖规则、数据范围与缓存一致性由上层 Service 负责。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
public interface ProductMapper extends BaseMapper<ProductDO> {
    /**
     * 在规格替换事务中锁住菜品行，避免两个完整替换交错写入；锁随事务提交或回滚释放。
     */
    @Select("SELECT * FROM products WHERE product_id = #{productId} FOR UPDATE")
    ProductDO selectForSpecificationUpdate(@Param("productId") Long productId);

    /**
     * 一次读取顾客可见菜品的图片，不加载完整菜单或逐项查询。
     */
    @Select("""
            <script>
            SELECT p.product_id, p.window_id, p.image_file_key
            FROM products p
            JOIN dining_windows w ON w.window_id = p.window_id AND w.status = 1
            JOIN restaurants r ON r.restaurant_id = w.restaurant_id AND r.status = 1
            LEFT JOIN product_categories c ON c.category_id = p.category_id AND c.window_id = p.window_id
            WHERE p.sale_status = 1
              AND (p.category_id IS NULL OR p.category_id = 0 OR c.status = 1)
              AND p.product_id IN
              <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY p.product_id
            </script>
            """)
    List<ProductDO> selectPublicImageProducts(@Param("ids") List<Long> ids);

    /**
     * 按菜品编号批量读取展示名称，供跨服务只读展示（如管理端菜品评价列表）使用。
     *
     * <p>不过滤上下架状态，历史评价所属菜品即使已下架仍需展示原名；只读取主键与名称两列，
     * 不加载价格、规格或图片，避免把菜品详情暴露给仅需名称的服务。调用方负责先校验
     * 编号集合非空且数量有上限，避免生成非法或过长的 IN 条件。</p>
     *
     * @param ids 菜品编号集合，调用方保证非空且已去重
     * @return 命中菜品的持久化行，仅填充 productId 与 productName
     */
    @Select("""
            <script>
            SELECT product_id, product_name
            FROM products
            WHERE product_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY product_id
            </script>
            """)
    List<ProductDO> selectNamesByIds(@Param("ids") Collection<Long> ids);

}
