package com.hbue.ordering.comment.api.error;

import com.hbue.ordering.common.core.error.ErrorCode;

/**
 * 评价与评论讨论的业务错误码。
 *
 * <p>发表评价是学生下单后的必经一步，而失败原因原先都堆在 {@code COMMON_409} 里：
 * 「该订单的这道菜已经评价」「订单完成后才能评价」「该评论已不可回复」——
 * 这三句话对应的界面动作完全不同：前两者应当收起评价入口（一个已评过、一个还评不了），
 * 后者应当在讨论区收起输入框。页面靠文案做字符串匹配是不可维护的，必须有码。</p>
 *
 * <p>收录标准与其它域一致：<b>调用方知道码之后会采取不同动作</b>。</p>
 *
 * <ul>
 *   <li>{@link #ALREADY_REVIEWED}：入口改为「查看我的评价」，不再允许重复提交；</li>
 *   <li>{@link #ORDER_NOT_COMPLETED}：入口整体收起，订单完成后再出现；</li>
 *   <li>{@link #DISCUSSION_CLOSED}：讨论已被锁定或删除，收起回复框；</li>
 *   <li>{@link #CONTENT_CHANGED}：乐观锁冲突，重新拉取而不是原地重试；</li>
 *   <li>{@link #REVIEW_NOT_FOUND}：目标已被删除，退回列表。</li>
 * </ul>
 *
 * <p>刻意不收录：</p>
 *
 * <ul>
 *   <li><b>评分/内容格式不合规</b>（字数、标签数量、图片张数）：属于参数校验，前端本可先校验，
 *       继续用 {@code COMMON_400} 并附带具体文案；</li>
 *   <li><b>「仅购买过该商品的用户可以评论」「不能评论自己的内容」</b>：权限类拒绝，是 403 语义，
 *       与「状态冲突」分开由通用码承载，给它们单独编业务码只会让码表变脏；</li>
 *   <li><b>评价图片未同步、评价内容暂不可用</b>：服务侧异步延迟，学生除重试外无动作可做，
 *       保留 {@code COMMON_503}。</li>
 * </ul>
 *
 * <p>状态段一律 409：这些失败都是「请求合法但目标当前状态不允许」，不是参数错误；
 * 也绝不能用 401，学生端会把 401 当成登录失效并清空凭据。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public enum CommentErrorCode implements ErrorCode {

    /**
     * 评价或评论已不存在（删除、撤回或被风控隐藏）。
     */
    REVIEW_NOT_FOUND("COMMENT_404_01", "评价不存在或已被删除", 404),

    /**
     * 该订单（或该订单的这道菜、这家店铺）已经评价过。
     *
     * <p>实际提示由抛出点补充具体对象，例如「该订单的这道菜已经评价」。</p>
     */
    ALREADY_REVIEWED("COMMENT_409_01", "该订单已经评价过", 409),

    /**
     * 订单尚未完成，暂不能评价。
     *
     * <p>这是确定性拒绝：立刻重试永远不会成功，前端应收起入口。</p>
     */
    ORDER_NOT_COMPLETED("COMMENT_409_02", "订单完成后才能评价", 409),

    /**
     * 讨论已被锁定、删除或不再接受回复。
     */
    DISCUSSION_CLOSED("COMMENT_409_03", "该评论已不可回复", 409),

    /**
     * 评价/评论内容已被其它操作改动，页面持有的版本已过期。
     */
    CONTENT_CHANGED("COMMENT_409_04", "评价内容已变化，请刷新后重试", 409);

    /**
     * 稳定的错误码字符串。
     */
    private final String code;

    /**
     * 默认中文提示。
     */
    private final String message;

    /**
     * 该错误码对应的 HTTP 状态码，必须与码值中的状态段一致。
     */
    private final int httpStatus;

    /**
     * 创建评价业务错误码。
     *
     * @param code       错误码字符串
     * @param message    默认提示
     * @param httpStatus 该错误码对应的 HTTP 状态码
     */
    CommentErrorCode(String code, String message, int httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    /**
     * 获取错误码字符串。
     *
     * @return 错误码
     */
    @Override
    public String code() {
        return code;
    }

    /**
     * 获取默认提示。
     *
     * @return 默认中文提示
     */
    @Override
    public String message() {
        return message;
    }

    /**
     * 获取该错误码对应的 HTTP 状态码。
     *
     * @return HTTP 状态码
     */
    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
