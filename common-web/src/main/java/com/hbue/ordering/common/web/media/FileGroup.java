package com.hbue.ordering.common.web.media;

/**
 * 文件类型组：调用方用它声明「我这次只接受哪一类文件」。
 *
 * <p>类型组由文件服务侧配置定义（{@code file.groups}），组内包含允许的扩展名、大小上限
 * 与下载方式。调用方不关心具体扩展名，只判断「业务单据上能不能放这一类东西」：头像只接受
 * {@link #IMAGE}，工单附件只接受 {@link #DOCUMENT}。</p>
 *
 * <p>这里显式列出组名而不是用字符串，是为了让拼错立刻变成编译错误；代价是文件服务新增
 * 类型组时 common-web 需要同步加常量，而这恰好是必要的：调用方本来就要在代码里决定
 * 「接不接受这一类」。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public enum FileGroup {

    /**
     * 图片组：头像、商品图、门店图、评价图。
     */
    IMAGE("图片", "image/"),

    /**
     * 文档组：工单附件等只允许下载、不内联打开的文件。
     */
    DOCUMENT("文档", null),

    /**
     * 知识库文档组：AI 知识库原件（PDF / Markdown / 纯文本），仅管理员上传。
     *
     * <p>与 {@link #DOCUMENT} 分开而不是复用，是因为文档组允许学生上传工单附件且只放行 PDF；
     * 知识库需要放开 md/txt 并限制为管理角色，混用会顺带扩大学生附件上传的格式与权限面。</p>
     */
    KNOWLEDGE("知识库文档", null);

    /**
     * 组的中文名，仅用于拼装可直接展示的错误文案。
     */
    private final String label;

    /**
     * 该组文件的 MIME 前缀；为空表示不额外限制。
     */
    private final String contentTypePrefix;

    FileGroup(String label, String contentTypePrefix) {
        this.label = label;
        this.contentTypePrefix = contentTypePrefix;
    }

    /**
     * 取组的中文名。
     *
     * @return 中文名
     */
    public String label() {
        return label;
    }

    /**
     * 判断 MIME 类型是否与组的基本语义相符。
     *
     * <p>类型组的配置由文件服务侧维护，理论上组与 MIME 一定自洽。这里再判一次前缀，是为了
     * 挡住「策略配置写错，把非图片的扩展名登记进 IMAGE 组」这类配置事故：调用方声明只要
     * 图片时，非 {@code image/} 的内容一律不认。</p>
     *
     * @param contentType 文件服务返回的 MIME 类型
     * @return 相符返回 true；组未声明前缀时恒为 true
     */
    public boolean matchesContentType(String contentType) {
        // 未声明前缀的组不做额外限制。
        if (contentTypePrefix == null) {
            return true;
        }
        return contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).startsWith(contentTypePrefix);
    }

    /**
     * 解析文件服务返回的组名。
     *
     * @param name 组名，大小写不敏感
     * @return 对应枚举；为空或未知组名时返回 null，调用方必须据此拒绝
     */
    public static FileGroup of(String name) {
        // 空值说明文件服务没有回传组名，与未知组名同样处理。
        if (name == null || name.isBlank()) {
            return null;
        }
        String candidate = name.trim();
        for (FileGroup group : values()) {
            if (group.name().equalsIgnoreCase(candidate)) {
                return group;
            }
        }
        return null;
    }
}
