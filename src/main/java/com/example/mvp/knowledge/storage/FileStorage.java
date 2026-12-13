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
     * <h3>★ 站 35：失败必须【抛出】，不能吞</h3>
     * <p>★ <b>为什么</b>：删除文档时，DB 侧（文档行 / 块行 / 向量行）与对象存储是<b>两笔账</b>。
     * 若这里把异常吞掉只打一行 WARN，那么「MinIO 抽风」时管理台照样显示
     * <b>「已移除」</b>，而对象<b>还留在桶里</b> ⇒ 管理员既看不见、也清不掉
     * （管理台只列 DB 里的文档）⇒ 对象存储只增不减。
     * <br>⇒ 改成抛出：调用方据此把「文档已删、但原文件没删」这件事<b>如实告诉管理员</b>
     * （{@code KnowledgeDeleteOutcome}），而不是只进日志。
     * <br>★ 注意：<b>不存在不算错</b>仍然成立（S3/MinIO 的 {@code removeObject} 对不存在的对象不报错）
     * ⇒ 重复删除是幂等的。</p>
     *
     * @param url {@link #put} 返回的 URL
     * @throws RuntimeException 删除失败（对象存储不可用等）⇒ <b>调用方必须处理</b>
     */
    void delete(String url);

    /** 存储是否可用（不可用时管理面直接报「未配置」而不是抛 500）。 */
    boolean available();
}
