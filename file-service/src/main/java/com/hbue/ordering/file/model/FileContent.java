package com.hbue.ordering.file.model;

import java.io.InputStream;

/**
 * 文件内容读取的返回载体。
 *
 * <p>承载文件内容流及其类型、原始文件名与长度，供内容接口设置响应头并写出响应体；
 * 只在服务层内部传递，不作为持久化映射对象或对外响应体。</p>
 *
 * <p>内容以流的形式交付而不是字节数组：文档组单文件上限 20MB，若在此处读成
 * {@code byte[]}，几个并发下载就会把堆撑满；流在控制器的响应体写出时被消费。
 * 流的关闭责任随载体转移给控制层，由响应体的消息转换器负责。</p>
 *
 * <p>放在 model 包而不是 service 包：它是数据载体而非可注入的服务，
 * 与 {@code FileStorageService} 的接口方法签名一起构成"读文件"的返回值契约。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
public class FileContent {

    /**
     * 文件内容输入流。
     */
    private final InputStream contentStream;

    /**
     * MIME 类型。
     */
    private final String contentType;

    /**
     * 原始文件名。
     */
    private final String originalName;

    /**
     * 内容字节数，用于响应的 Content-Length。
     */
    private final long contentLength;

    /**
     * 是否允许浏览器内联打开。
     *
     * <p>由文件业务类型所属的类型组决定：图片内联，文档一律下载。把判定放在服务层，
     * 是因为类型组策略只有服务层持有；控制器只负责照此写响应头。</p>
     *
     * <p>该标记同时决定访问策略：内联意味着内容会被页面直接引用，必然匿名可取；
     * 禁止内联的组按私有文件处理，取其内容必须已认证。</p>
     */
    private final boolean inline;

    /**
     * 创建文件内容载体。
     *
     * @param contentStream 文件内容输入流
     * @param contentType   MIME 类型
     * @param originalName  原始文件名
     * @param contentLength 内容字节数
     * @param inline        是否允许浏览器内联打开
     */
    public FileContent(InputStream contentStream, String contentType, String originalName,
                       long contentLength, boolean inline) {
        this.contentStream = contentStream;
        this.contentType = contentType;
        this.originalName = originalName;
        this.contentLength = contentLength;
        this.inline = inline;
    }

    /**
     * 获取文件内容输入流。
     *
     * @return 文件内容输入流
     */
    public InputStream getContentStream() {
        return contentStream;
    }

    /**
     * 获取 MIME 类型。
     *
     * @return MIME 类型
     */
    public String getContentType() {
        return contentType;
    }

    /**
     * 获取原始文件名。
     *
     * @return 原始文件名
     */
    public String getOriginalName() {
        return originalName;
    }

    /**
     * 获取内容字节数。
     *
     * @return 内容字节数
     */
    public long getContentLength() {
        return contentLength;
    }

    /**
     * 是否允许浏览器内联打开。
     *
     * @return 允许内联返回 true，否则按附件下载
     */
    public boolean isInline() {
        return inline;
    }
}
