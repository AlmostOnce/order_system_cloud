package com.hbue.ordering.user.vo;

/**
 * 违规昵称处置结果（违规昵称处置方案 §5.1）。
 *
 * <p>管理端据 {@code nickname} 在结果提示中回显新昵称（含完整的 16 位标记），
 * 据 {@code violation} 决定是否追加「已自动封禁 7 天」；{@code blacklisted}
 * 表示原昵称已进入黑名单（含早已存在的情形）。</p>
 *
 * @param nickname    处置后的昵称（固定「违规昵称#16位标记」，由系统生成，管理员不能指定）
 * @param blacklisted 原昵称是否已进黑名单
 * @param violation   实际执行的处罚：WARN / AUTO_BAN_7D
 */
public record NicknameResetVO(String nickname, boolean blacklisted, String violation) {
}
