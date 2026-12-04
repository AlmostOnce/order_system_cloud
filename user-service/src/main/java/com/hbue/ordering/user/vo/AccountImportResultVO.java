package com.hbue.ordering.user.vo;

import java.util.List;

/**
 * 账号批量导入的整体结果。
 *
 * <p>预览与执行共用同一结构：预览只做校验，{@code appliedCount} 恒为 0；执行时
 * 只有全部行校验通过才会逐行提交，因此 {@code errorCount > 0} 时
 * {@code appliedCount} 一定为 0。前端据此决定是否允许点击「确认导入」：
 * 存在错误行时禁用，修正后重新预览。</p>
 *
 * @param total        数据行总数，不含表头
 * @param validCount   校验通过的行数（含无需变更的行）
 * @param changeCount  需要变更的行数
 * @param errorCount   存在错误、不会执行的行数
 * @param appliedCount 已实际提交变更的行数；预览时为 0
 * @param rows         逐行明细，顺序与文件一致
 * @author order-system
 * @date 2026-12-04
 */
public record AccountImportResultVO(
        int total,
        int validCount,
        int changeCount,
        int errorCount,
        int appliedCount,
        List<AccountImportRowVO> rows
) {
}
