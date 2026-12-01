package com.hbue.ordering.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.file.model.FileBlacklistDO;

/**
 * 文件内容黑名单表的数据访问接口。
 *
 * <p>继承 MyBatis-Plus 的基础 CRUD 能力；封禁判定与写入时机由存储服务负责，
 * 本接口只负责持久化访问。查重依赖 object_key 唯一索引，插入用 IGNORE 语义
 * 保证重复封禁幂等。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public interface FileBlacklistMapper extends BaseMapper<FileBlacklistDO> {
}
