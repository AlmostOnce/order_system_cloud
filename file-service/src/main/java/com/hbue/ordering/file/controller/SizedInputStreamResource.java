package com.hbue.ordering.file.controller;

import org.springframework.core.io.InputStreamResource;

import java.io.InputStream;

/**
 * 带显式长度的输入流资源，供文件内容接口以流写出响应体。
 *
 * <p>{@link InputStreamResource} 的 {@code contentLength()} 依赖流自身的 {@code available()}，
 * 对文件流并不准确；这里用元数据里的字节数覆盖，保证 Content-Length 与实体长度一致，
 * 客户端才能显示正确的下载进度。流只被读取一次，关闭由消息转换器负责。</p>
 *
 * <p>对外下载与内部读取共用本类，避免两处各写一份长度覆盖逻辑。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
final class SizedInputStreamResource extends InputStreamResource {

    /**
     * 内容字节数；小于等于 0 表示长度未知。
     */
    private final long contentLength;

    /**
     * 创建带长度的流资源。
     *
     * @param inputStream   内容输入流
     * @param contentLength 内容字节数
     */
    SizedInputStreamResource(InputStream inputStream, long contentLength) {
        super(inputStream, "file content");
        this.contentLength = contentLength;
    }

    /**
     * {@inheritDoc}
     *
     * <p>返回 -1 表示长度未知，让消息转换器不要写入 Content-Length，
     * 而不是写一个 0 把实体截断。</p>
     */
    @Override
    public long contentLength() {
        return contentLength > 0 ? contentLength : -1;
    }
}
