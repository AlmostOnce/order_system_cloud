package com.hbue.ordering.comment.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端菜品评价视图。
 *
 * <p>供总经理与餐厅经理在管理端按管理范围查看菜品评价并进入讨论区处置。
 * 与公开评价视图的差异有两点：额外补全菜品名称与档口名称，便于管理者识别对象；
 * 不返回作者内部编号、订单编号与幂等摘要，匿名评价仍按公开口径脱敏昵称与头像，
 * 真实身份只保留在服务端供追责核查。</p>
 *
 * <p>名称属于展示字段：商品服务暂不可用或菜品/档口已物理缺失时对应名称可能为 null，
 * 前端回退展示编号，不阻断评价正文与讨论处置。</p>
 *
 * @param commentId       公开评价标识
 * @param productId       菜品编号
 * @param productName     菜品名称，缺失时为 null
 * @param windowId        档口编号
 * @param windowName      档口名称，缺失时为 null
 * @param authorName      作者展示名（匿名评价为脱敏名）
 * @param authorAvatarUrl 作者头像地址（匿名评价为空串）
 * @param score           评分
 * @param content         正文
 * @param images          图片访问地址
 * @param tags            标签
 * @param createdAt       发布时间
 * @param discussionCount 顶层评论数
 * @param discussions     顶层评论预览，最多三条
 * @author order-system
 * @date 2026-12-30
 */
public record AdminProductCommentVO(
        String commentId,
        Long productId,
        String productName,
        Long windowId,
        String windowName,
        String authorName,
        String authorAvatarUrl,
        int score,
        String content,
        List<String> images,
        List<String> tags,
        LocalDateTime createdAt,
        int discussionCount,
        List<ReviewDiscussionVO> discussions
) {
}
