package com.example.mvp.knowledge.parser;

/**
 * ★ 站 30：<b>MIME 探测器</b>端口 —— 「文件头 + 文件名 ⇒ MIME」。
 *
 * <h3>为什么单独一个端口</h3>
 * <p>站 28 的 {@code DocumentParser} 把「探测 MIME」「判断能不能解析」「抽出纯文本」
 * 三件事捆在一起；站 30 起这三件事分属三层：
 * <b>探测</b>（本端口）→ <b>路由与解析</b>（{@code ParserRegistry} + 各解析器）→ <b>切块</b>。
 * 上传接口只需要前两件：先探测 MIME，再问注册表「这个 MIME 有解析器认领吗」。</p>
 */
public interface MimeDetector {

    /**
     * 探测 MIME。
     *
     * @param head     文件头若干字节
     * @param filename 原始文件名（很多类型的 MIME 只能靠扩展名区分）
     * @return MIME（探测不出时返回 {@code application/octet-stream}）
     */
    String detect(byte[] head, String filename);
}
