package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识文档台账。正文由文件服务保存，向量块单独登记在向量账本中。
 * 文档版本标记影响检索的变更，索引状态记录最近一次处理进度。
 */
@Data
@TableName("ai_knowledge_document")
public class AiKnowledgeDocumentDO {
    /** 数据库生成的文档编号，同时用于关联向量块。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    /** 用于检索与来源引用的文档标题。 */
    private String title;
    /** 规则、问答、指南等分类编码。 */
    private String category;
    /** 文件服务原件键，正文不保存在本表。 */
    private String fileKey;
    /** 上传时的文件名，仅用于展示。 */
    private String fileName;
    /** 原件格式，供解析器选择读取方式。 */
    private String fileExt;
    /** 原件内容摘要，用于识别替换。 */
    private String fileSha256;
    /** 原件字节数。 */
    private Long fileSize;
    /** 标题、分类或原件变化时递增。 */
    private Integer docVersion;
    /** 1 参与检索，0 停用。 */
    private Integer enabled;
    /** PENDING、INDEXING、READY 或 FAILED。 */
    private String indexStatus;
    /** 当前索引进度百分比，0-100；仅 INDEXING 期间有意义，成功固定 100。 */
    private Integer indexProgress;
    /** 已写入的文本块数量；INDEXING 期间随批次增长，成功后为最终块数。 */
    private Integer chunkCount;
    /** 本次索引解析出的文本块总数，成功后与 chunkCount 一致。 */
    private Integer chunkTotal;
    /** 最近成功使用的切分与元数据版本。 */
    private String indexSchemaVersion;
    /** 最近成功使用的向量模型名称。 */
    private String embeddingModel;
    /** 最近成功写入的向量维度。 */
    private Integer embeddingDimension;
    /** 最近一次失败的摘要，最多 500 字符。 */
    private String lastError;
    /** 最近成功索引时间。 */
    private LocalDateTime lastIndexedAt;
    /** 连续失败次数，成功后归零。 */
    private Integer retryCount;
    /** 创建文档的管理员编号。 */
    private Long createdBy;
    /** 最近修改文档的管理员编号。 */
    private Long updatedBy;
    /** 逻辑删除标记，1 表示已删除。 */
    private Integer isDeleted;
    /** 数据库写入的创建时间。 */
    private LocalDateTime createdAt;
    /** 数据库维护的最近更新时间。 */
    private LocalDateTime updatedAt;
}
