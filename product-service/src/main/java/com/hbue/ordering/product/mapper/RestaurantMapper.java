package com.hbue.ordering.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.product.model.RestaurantDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/**
 * 餐厅表的数据访问接口。
 *
 * <p>继承 MyBatis-Plus 的基础 CRUD 能力；餐厅权限、停用约束和展示规则
 * 由管理服务校验，本接口只负责持久化访问。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
public interface RestaurantMapper extends BaseMapper<RestaurantDO> {

    /**
     * 按餐厅 ID 批量读取名称，供档口列表一页一次补齐所属餐厅。
     *
     * <p>只取主键与名称两列：调用方只需要展示文案，不读联系方式、公告等管理字段。
     * 已删除的餐厅不会出现在结果中，由调用方按空名称处理；空集合由服务层提前返回，
     * 禁止拼出 {@code IN ()} 这类非法 SQL。</p>
     *
     * @param restaurantIds 餐厅主键，调用方保证非空
     * @return 餐厅列表，仅含主键与名称
     */
    @Select("""
            <script>
            SELECT restaurant_id, restaurant_name
            FROM restaurants
            WHERE restaurant_id IN
              <foreach collection="restaurantIds" item="restaurantId" open="(" separator="," close=")">#{restaurantId}</foreach>
            </script>
            """)
    List<RestaurantDO> selectNamesByIds(@Param("restaurantIds") Collection<Long> restaurantIds);
}
