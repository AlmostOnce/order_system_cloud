package com.hbue.ordering.file.storage;

/**
 * 魔数识别结果。
 *
 * <p>只回答「这段字节的真实格式是什么」，不回答「当前业务类型允不允许」。
 * 识别是全局的、与业务无关；授权由
 * {@link com.hbue.ordering.file.config.FileGroupPolicy#allows(String)} 按类型组完成。
 * 两者拆开的目的是：放开 PDF 只需让某个组允许 {@code pdf}，
 * 而不是把所有业务类型一起放开。</p>
 *
 * @param ext         小写扩展名，如 {@code jpg}、{@code pdf}
 * @param contentType 对应的 MIME 类型
 * @author order-system
 * @date 2026-12-01
 */
public record DetectedFormat(String ext, String contentType) {
}
