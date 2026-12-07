package com.hbue.ordering.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.user.model.UserDataScopeDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 用户数据范围数据访问接口。
 *
 * <p>负责访问 user_data_scopes 用户数据范围表。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@Mapper
public interface UserDataScopeMapper extends BaseMapper<UserDataScopeDO> {

    /**
     * 查询指定用户持有的全部数据范围。
     *
     * @param userId 用户 ID
     * @return 数据范围列表
     */
    @Select("""
            SELECT
                scope_id,
                user_id,
                scope_type,
                scope_ref,
                created_at,
                updated_at
            FROM user_data_scopes
            WHERE user_id = #{userId}
            ORDER BY scope_id
            """)
    List<UserDataScopeDO> selectByUserId(@Param("userId") Long userId);

    /**
     * 反查能管理指定档口的店主与餐厅经理。
     *
     * <p>角色与范围必须同时命中：角色限定店主/餐厅经理，范围命中该档口、
     * 该档口所属餐厅或全平台。总经理即使有平台范围也不在结果内——
     * 日常履约提醒只给一线角色。停用与已注销账号不接收。</p>
     *
     * @param windowId     档口 ID
     * @param restaurantId 档口所属餐厅 ID
     * @return 内部用户 ID，升序且去重
     */
    @Select("""
            SELECT DISTINCT u.user_id
            FROM users u
            JOIN user_data_scopes s ON s.user_id = u.user_id
            WHERE u.deleted_at IS NULL
              AND u.status = 1
              AND u.role_code IN ('STALL_MANAGER','RESTAURANT_MANAGER')
              AND (
                    (s.scope_type = 'WINDOW' AND s.scope_ref = #{windowId})
                 OR (s.scope_type = 'RESTAURANT' AND s.scope_ref = #{restaurantId})
                 OR s.scope_type = 'PLATFORM'
              )
            ORDER BY u.user_id
            """)
    List<Long> selectManagerIdsByWindow(
            @Param("windowId") Long windowId,
            @Param("restaurantId") Long restaurantId
    );
}
