package com.hbue.ordering.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.user.model.BalanceRecordDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.List;

/**
 * 余额流水数据访问接口。
 *
 * <p>负责访问 balance_records 余额流水表。幂等依赖表上的唯一键
 * {@code (user_id, biz_type, biz_ref, change_type)}；唯一键冲突后需要一次当前读回查，
 * 以避免重复读快照看不到对方已提交的流水。</p>
 *
 * @author order-system
 * @date 2026-10-14
 */
@Mapper
public interface BalanceRecordMapper extends BaseMapper<BalanceRecordDO> {

    /**
     * 回填流水的变动后余额。
     *
     * <p>流水先插入作为幂等占位（此时余额已知但尚未扣减），扣款成功后再回填，
     * 避免出现"流水已记账但余额未扣"的中间状态被外部读到。</p>
     *
     * @param recordId     流水记录 ID
     * @param balanceAfter 扣款后余额
     * @return 受影响行数
     */
    @Update("""
            UPDATE balance_records
            SET balance_after = #{balanceAfter}
            WHERE record_id = #{recordId}
            """)
    int updateBalanceAfter(
            @Param("recordId") Long recordId,
            @Param("balanceAfter") BigDecimal balanceAfter
    );

    /**
     * 调用方必须先锁用户行，避免两个退款同时读取旧累计金额后一起超退。
     */
    @Select("SELECT COALESCE(SUM(amount),0) FROM balance_records WHERE user_id=#{userId} AND original_biz_ref=#{paymentNo} AND change_type='REFUND'")
    BigDecimal sumRefunded(@Param("userId") Long userId, @Param("paymentNo") String paymentNo);

    /**
     * 唯一键冲突后按当前读回查同一笔扣款流水。
     *
     * <p>必须使用 {@code FOR UPDATE} 当前读：在可重复读隔离级别下，事务内的普通快照读会一直停留在
     * 冲突发生前的读视图，看不到并发事务刚刚提交的流水，从而把可幂等重放的请求误判为真实故障并返回 500。
     * 此时对端已提交，加锁读能返回最新版本；行已被唯一键索引定位，代价很小。</p>
     *
     * @param userId  用户 ID
     * @param bizType 业务类型
     * @param bizRef  业务单据引用
     * @return 同一笔扣款流水，不存在时返回 null
     */
    @Select("""
            SELECT * FROM balance_records
            WHERE user_id = #{userId}
              AND biz_type = #{bizType}
              AND biz_ref = #{bizRef}
              AND change_type = 'PAY'
            FOR UPDATE
            """)
    BalanceRecordDO selectPayForUpdate(
            @Param("userId") Long userId,
            @Param("bizType") String bizType,
            @Param("bizRef") String bizRef
    );

    /**
     * 按账号集合读取流水，供管理员勾选导出使用。
     *
     * <p>行数上限由业务层传入（多取一条判断是否超限），不在这里做截断；账号集合
     * 也由业务层先去重并限制个数，避免一次 IN 查询拉取全平台流水。返回顺序固定为
     * {@code user_id ASC, record_id ASC}：同一账号内按记账先后排列，便于财务对账；
     * 跨账号的展示顺序由业务层按勾选顺序重排，SQL 顺序只保证账号内稳定。</p>
     *
     * <p>封禁账号的流水同样返回：管理员处理申诉与退款核对需要完整历史。已注销账号
     * 由业务层在解析账号阶段排除，不会进入这里的账号集合。</p>
     *
     * @param userIds 已去重的账号内部主键集合
     * @param limit   业务层给定的取数上限（通常为导出上限 + 1）
     * @return 流水记录，按账号与记账先后排列，最多 limit 条
     */
    @Select("""
            <script>
            SELECT record_id, user_id, change_type, amount, balance_after, biz_type, biz_ref,
                   original_biz_ref, remark, created_at
            FROM balance_records
            WHERE user_id IN
            <foreach collection="userIds" item="userId" open="(" separator="," close=")">#{userId}</foreach>
            ORDER BY user_id ASC, record_id ASC
            LIMIT #{limit}
            </script>
            """)
    List<BalanceRecordDO> selectAdminLedgerByUserIds(
            @Param("userIds") List<Long> userIds,
            @Param("limit") int limit
    );
}
