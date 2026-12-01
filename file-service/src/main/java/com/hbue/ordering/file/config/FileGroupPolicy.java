package com.hbue.ordering.file.config;

import org.springframework.util.unit.DataSize;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 类型组策略：一组格式共享同一套大小上限与下载方式。
 *
 * <p>由 {@code file.groups.{组名}} 绑定，只回答「这个组能传什么、能多大、怎么下载」，
 * 不回答「谁能传」——谁能传由 {@link FilePolicyProperties#uploadRolesOf(String)} 单独约束。
 * 组名本身没有语义，语义完全来自这里的配置，新增类型只需加配置不改代码。</p>
 *
 * <p>扩展名在写入时统一转小写并去掉空白，避免配置里写 {@code JPG} 而魔数识别返回
 * {@code jpg} 导致「配了却不生效」。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public class FileGroupPolicy {

    /**
     * 组内允许的扩展名，全部小写。
     */
    private List<String> extensions = new ArrayList<>();

    /**
     * 组内单文件大小上限。
     */
    private DataSize maxSize = DataSize.ofMegabytes(5);

    /**
     * 是否允许浏览器内联打开；false 时以附件方式下载。
     */
    private boolean inline = true;

    /**
     * 组的中文名称，仅用于错误提示（如「图片」「文档」），可为空。
     */
    private String label;

    /**
     * 判断扩展名是否在该组允许列表内。
     *
     * @param ext 由魔数识别出的小写扩展名
     * @return 允许返回 true；扩展名为空或不在列表内返回 false
     */
    public boolean allows(String ext) {
        // 扩展名缺失说明识别失败，不能放行。
        if (ext == null || ext.isBlank()) {
            return false;
        }

        // 统一小写后比较，容忍配置大小写不一致。
        return extensions.contains(ext.toLowerCase(Locale.ROOT));
    }

    /**
     * 获取组内允许的扩展名。
     *
     * @return 小写扩展名列表
     */
    public List<String> getExtensions() {
        return extensions;
    }

    /**
     * 设置组内允许的扩展名，写入时统一转小写并丢弃空值。
     *
     * @param extensions 配置中的扩展名列表
     */
    public void setExtensions(List<String> extensions) {
        List<String> normalized = new ArrayList<>();
        if (extensions != null) {
            for (String extension : extensions) {
                if (extension == null || extension.isBlank()) {
                    continue;
                }
                normalized.add(extension.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.extensions = normalized;
    }

    /**
     * 获取单文件大小上限。
     *
     * @return 大小上限
     */
    public DataSize getMaxSize() {
        return maxSize;
    }

    /**
     * 设置单文件大小上限。
     *
     * @param maxSize 大小上限
     */
    public void setMaxSize(DataSize maxSize) {
        this.maxSize = maxSize;
    }

    /**
     * 是否允许浏览器内联打开。
     *
     * @return 允许内联返回 true
     */
    public boolean isInline() {
        return inline;
    }

    /**
     * 设置是否允许浏览器内联打开。
     *
     * @param inline 允许内联为 true
     */
    public void setInline(boolean inline) {
        this.inline = inline;
    }

    /**
     * 获取组的中文名称。
     *
     * @return 中文名称，未配置时为 null
     */
    public String getLabel() {
        return label;
    }

    /**
     * 设置组的中文名称。
     *
     * @param label 中文名称
     */
    public void setLabel(String label) {
        this.label = label;
    }
}
