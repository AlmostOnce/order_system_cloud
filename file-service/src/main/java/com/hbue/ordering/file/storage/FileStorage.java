package com.hbue.ordering.file.storage;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

/**
 * 文件存储介质抽象。
 *
 * <p>抽象出与具体介质无关的读写能力，当前由 {@link LocalFileStorage} 基于本地
 * 文件系统实现；后续如需接入 MinIO 或对象存储，只需新增实现而不改动业务层。
 * 所有方法以 {@code objectKey}（介质内相对路径）为唯一定位，调用方不得传入用户输入。</p>
 *
 * <p>读写都以流为单位：文档组单文件上限 20MB，把整份内容读进字节数组后并发几个请求
 * 就能压垮堆内存。流由调用方负责关闭——{@code store} 不会替调用方关闭传入流，
 * 以便同一份流在异常重试时仍可控。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
public interface FileStorage {

    /**
     * 判断指定对象键对应的文件是否已存在。
     *
     * <p>用于上传时的秒传判断：内容摘要相同时对象键一致，已存在则无需重复写盘。</p>
     *
     * @param objectKey 介质内相对路径
     * @return 文件存在返回 true，否则返回 false
     */
    boolean exists(String objectKey);

    /**
     * 将字节内容写入指定对象键。
     *
     * <p>保留该重载是为了小内容（测试、迁移脚本）写起来简单，生产上传路径应使用
     * {@link #store(String, InputStream)} 避免整块进内存。</p>
     *
     * @param objectKey 介质内相对路径
     * @param content   文件字节内容
     */
    default void store(String objectKey, byte[] content) {
        store(objectKey, new ByteArrayInputStream(content));
    }

    /**
     * 将输入流内容写入指定对象键。
     *
     * <p>写入时按需创建父目录，目标已存在时覆盖；写入失败抛出运行期异常，
     * 由上层转换为业务异常。传入流由调用方关闭。</p>
     *
     * @param objectKey 介质内相对路径
     * @param content   文件内容输入流
     */
    void store(String objectKey, InputStream content);

    /**
     * 打开指定对象键对应文件的读取流。
     *
     * <p>返回的流由调用方关闭。文件不存在时抛出业务异常（404 语义），
     * 而不是返回空流，避免把「文件丢了」表现成「文件是空的」。</p>
     *
     * @param objectKey 介质内相对路径
     * @return 文件内容输入流
     */
    InputStream loadStream(String objectKey);

    /**
     * 删除指定对象键对应的文件。
     *
     * <p>文件不存在时不做处理，保证删除操作的幂等性。</p>
     *
     * @param objectKey 介质内相对路径
     */
    void delete(String objectKey);
}
