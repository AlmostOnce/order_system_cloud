package com.hbue.ordering.user.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 昵称黑名单词条持久化对象（违规昵称处置方案 §4.3，表 nickname_blacklist）。
 *
 * <p>两个来源：处置「重置昵称」时自动收录原昵称（source=RESET，同事务写入，
 * 让用户改不回原名也改不成任何包含原名的字符串）；管理员在黑名单页人工补录
 * 尚未处置但已知的违规词（source=MANUAL）。匹配用 {@code normalized} 列：
 * 应用层按 NFKC + 去空白 + 小写生成，保证「代 刷」与「代刷」归并为同一词条。</p>
 *
 * <p>误收录不做物理删除兜底：{@code enabled=0} 停用即可恢复该词可用；
 * 物理删除仅用于彻底移除错误词条。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Data
@TableName("nickname_blacklist")
public class NicknameBlacklistDO {

    /**
     * 词条 ID。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 词条原文，按录入时的写法保存（展示用，不参与匹配）。
     */
    @TableField("term")
    private String term;

    /**
     * 匹配键：NFKC + 去全部空白/零宽 + 小写，应用层生成，全库唯一。
     */
    @TableField("normalized")
    private String normalized;

    /**
     * 来源：MANUAL 人工录入 / RESET 处置自动收录。
     */
    @TableField("source")
    private String source;

    /**
     * 是否生效：1 生效 / 0 停用（误收录时停用，不覆盖已有昵称）。
     */
    @TableField("enabled")
    private Integer enabled;

    /**
     * 备注，如「误判，2026-12-05 停用」。
     */
    @TableField("note")
    private String note;

    /**
     * 录入人；自动收录时为执行处置的管理员。
     */
    @TableField("operator_id")
    private Long operatorId;

    /**
     * 录入时间。
     */
    @TableField("created_at")
    private LocalDateTime createdAt;

    /**
     * 更新时间。
     */
    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
