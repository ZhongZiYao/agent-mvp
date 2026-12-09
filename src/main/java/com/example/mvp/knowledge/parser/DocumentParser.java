package com.example.mvp.knowledge.parser;

import java.io.InputStream;

/**
 * ★ 站 28：<b>文档解析端口</b>（把上传的文件变成纯文本）。
 *
 * <h3>为什么是端口</h3>
 * <p>不同格式要用不同的解析器（PDF / Word / Markdown / HTML…），
 * 而「能不能解析这个类型」必须在<b>存文件之前</b>就知道
 * ⇒ 有一个「路由表」：{@link #canParse(String)}。</p>
 *
 * <p>★ 照 ragent 的纪律：**不支持的类型直接拒绝，不落库** ——
 * 免得留下一个「永远切不出块的孤儿文档」，
 * 而且失败要发生在【第一个副作用之前】。</p>
 */
public interface DocumentParser {

    /**
     * 这个解析器能不能处理该 MIME。
     *
     * @param mimeType MIME（用 Tika 的 {@code detect} 判出来的，不是浏览器给的那种）
     */
    boolean canParse(String mimeType);

    /**
     * 识别内容类型（MIME）。
     *
     * <p>★ 上传时浏览器给的 {@code Content-Type} 常常不可信（有的给
     * {@code application/octet-stream}，有的给 {@code text/plain} 一律乱填）⇒
     * 要用「内容 + 文件名」一起判（Tika 的 {@code detect}）。</p>
     *
     * @param head     文件头若干字节
     * @param filename 原始文件名（后缀是重要线索）
     */
    String detect(byte[] head, String filename);

    /**
     * 解析成纯文本。
     *
     * @param content  文件内容
     * @param mimeType MIME
     * @return 解析结果（正文 + 检测到的类型）
     */
    ParsedDocument parse(InputStream content, String mimeType);

    /**
     * 解析结果。
     *
     * @param text       纯文本正文
     * @param mimeType   实际检测到的 MIME
     * @param textLength 文本长度（便于日志与排障）
     */
    record ParsedDocument(String text, String mimeType, int textLength) {
    }
}
