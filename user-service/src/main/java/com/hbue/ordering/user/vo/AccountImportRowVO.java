package com.hbue.ordering.user.vo;

import java.util.List;

/**
 * 账号批量导入的单行结果。
 *
 * <p>同时用于预览与执行：预览时 {@code applied} 恒为 false；执行时只有真正提交了
 * 角色或状态变更的行才为 true，无需变更的行保持 false 并在 {@code errors} 为空时
 * 表示「已校验通过、无变化」。前端据此逐行展示结果，不把整份文件简化为一个成败。</p>
 *
 * @param line               CSV 行号，表头为第 1 行，便于管理员回到文件定位
 * @param identifier         导入文件中的用户号（或用户名、完整邮箱）
 * @param username           匹配到的账号用户名；未匹配时为 null
 * @param currentRoleCode    账号当前角色编码；未匹配时为 null
 * @param currentStatusLabel 账号当前状态中文标签；未匹配时为 null
 * @param targetRoleCode     目标角色编码；未填写表示不改
 * @param targetStatusLabel  目标状态中文标签；未填写表示不改
 * @param matched            是否唯一匹配到账号（已注销、注销处理中或本人账号也会匹配，但会在 errors 中说明原因）
 * @param changed            是否存在需要执行的变更
 * @param applied            本次请求是否已实际提交变更；状态成功而角色失败时仍为 true
 * @param errors             该行错误或未完成的变更说明；预览阶段非空表示该行不会执行
 * @author order-system
 * @date 2026-12-04
 */
public record AccountImportRowVO(
        int line,
        String identifier,
        String username,
        String currentRoleCode,
        String currentStatusLabel,
        String targetRoleCode,
        String targetStatusLabel,
        boolean matched,
        boolean changed,
        boolean applied,
        List<String> errors
) {
}
