package com.hbue.ordering.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.file.model.FileBlacklistDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 文件内容黑名单表的数据访问接口。
 *
 * <p>继承 MyBatis-Plus 的基础 CRUD 能力；封禁判定与写入时机由存储服务负责，
 * 本接口只负责持久化访问。查重依赖 object_key 唯一索引，插入用 IGNORE 语义
 * 保证重复封禁幂等。</p>
 *
 * <p>管理端列表使用独立的注解查询：筛选条件多且全部可选，键集分页（id 倒序）
 * 必须与筛选条件一起下推到数据库，不能先查全表再在内存里分页。所有业务值
 * （关键词、业务类型、状态、游标、条数）都通过 {@code #{...}} 绑定，不拼接。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public interface FileBlacklistMapper extends BaseMapper<FileBlacklistDO> {

    /**
     * 管理端按条件查询黑名单记录，游标为上一页最后一条记录的 id。
     *
     * @param keywordPattern 已转义并带 {@code %} 的关键词匹配串，可为 null；匹配对象键、
     *                       来源文件键与原始文件名
     * @param bizType        业务类型精确筛选，可为 null
     * @param status         状态筛选：1 生效、0 已解封，可为 null
     * @param cursorId       游标主键，只查小于它的记录；首屏为 null
     * @param limit          查询条数，服务端已收敛；调用方通常传 pageSize + 1 判断还有没有下一页
     * @return 按主键倒序排列的黑名单记录
     */
    @Select("""
            <script>
            SELECT id, object_key, source_file_key, biz_type, biz_ref, uploader_id,
                   original_name, content_type, file_size, reason, operator_id, source,
                   status, revoked_by, revoked_at, created_at
            FROM file_blacklist
            WHERE 1 = 1
            <if test="status != null">
                AND status = #{status}
            </if>
            <if test="bizType != null and bizType != ''">
                AND biz_type = #{bizType}
            </if>
            <if test="keywordPattern != null">
                AND (
                    object_key LIKE #{keywordPattern} ESCAPE '!'
                    OR source_file_key LIKE #{keywordPattern} ESCAPE '!'
                    OR original_name LIKE #{keywordPattern} ESCAPE '!'
                )
            </if>
            <if test="cursorId != null">
                AND id &lt; #{cursorId}
            </if>
            ORDER BY id DESC
            LIMIT #{limit}
            </script>
            """)
    List<FileBlacklistDO> selectAdminPage(
            @Param("keywordPattern") String keywordPattern,
            @Param("bizType") String bizType,
            @Param("status") Integer status,
            @Param("cursorId") Long cursorId,
            @Param("limit") int limit
    );
}
