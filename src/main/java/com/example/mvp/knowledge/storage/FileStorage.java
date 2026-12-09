package com.example.mvp.knowledge.storage;

import java.io.InputStream;

/**
 * ★ 站 28：<b>文件存储端口</b>（上传的原始文件放哪）。
 *
 * <h3>为什么是端口而不是直接写 MinIO</h3>
 * <p>ragent 那边的抽象是「存 URL」：{@code fileUrl} 落库，取文件时按 URL 反查。
 * 本站照抄这个抽象 ⇒ 换存储实现（本地磁盘 / 别的对象存储）<b>不改任何调用方</b>。</p>
 */
public interface FileStorage {

    /**
     * 存一个文件。
     *
     * @param key         对象名（建议带 docId 前缀，便于按文档清理）
     * @param content     内容流
     * @param contentType MIME（用于回读时的 Content-Type）
     * @return 可回读的 URL
     */
    String put(String key, InputStream content, String contentType);

    /**
     * 取一个文件。
     *
     * @param url {@link #put} 返回的 URL
     * @return 内容流（调用方负责关闭）
     */
    InputStream get(String url);

    /**
     * 删一个文件（<b>不存在时不算错</b> —— 幂等）。
     *
     * @param url {@link #put} 返回的 URL
     */
    void delete(String url);

    /** 存储是否可用（不可用时管理面直接报「未配置」而不是抛 500）。 */
    boolean available();
}
