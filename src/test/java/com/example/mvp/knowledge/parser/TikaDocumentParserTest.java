package com.example.mvp.knowledge.parser;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 28：<b>Tika 解析器</b>的语义用例（本地跑，不联网、不连外部服务）。
 *
 * <h3>最要紧的一条</h3>
 * <p>{@link #canParse(String)} 必须在<b>存文件之前</b>给出结论 ——
 * 「不支持的类型」要在第一个副作用之前就拒掉，否则会留下
 * 「存了文件但永远切不出块」的孤儿文档。</p>
 */
class TikaDocumentParserTest {

    private final TikaDocumentParser parser = new TikaDocumentParser();

    @Test
    @DisplayName("站28-06：白名单内的类型可解析（含带参数的 MIME）")
    void supportedTypesAreAccepted() {
        assertTrue(parser.canParse("text/plain"));
        assertTrue(parser.canParse("text/markdown"));
        // ★ 真机实测：Tika 给 .md 的类型是 text/x-web-markdown
        assertTrue(parser.canParse("text/x-web-markdown"), "Markdown 的实际 MIME 也要在白名单里");
        assertTrue(parser.canParse("text/plain; charset=UTF-8"), "带 charset 参数也要认");
        assertTrue(parser.canParse("application/pdf"));
        assertTrue(parser.canParse("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
    }

    @Test
    @DisplayName("站28-07：白名单外的类型直接拒绝（不留孤儿文件）")
    void unsupportedTypesAreRejected() {
        assertFalse(parser.canParse("application/octet-stream"));
        assertFalse(parser.canParse("application/zip"));
        assertFalse(parser.canParse("image/png"));
        assertFalse(parser.canParse(null));
        assertFalse(parser.canParse(""));
    }

    @Test
    @DisplayName("站28-08：MIME 识别按【内容 + 文件名】来（浏览器给的值不可信）")
    void detectUsesContentAndFilename() {
        byte[] text = "退款审核通过后，款项将在 3 个工作日内原路返回。".getBytes(StandardCharsets.UTF_8);

        assertTrue(parser.detect(text, "policy.md").startsWith("text/"),
                "纯文本内容应当识别成 text/*，实际：" + parser.detect(text, "policy.md"));
    }

    @Test
    @DisplayName("站28-09：纯文本解析出正文（长度可读）")
    void parsesPlainText() {
        String text = "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。";

        DocumentParser.ParsedDocument parsed = parser.parse(
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), "text/plain");

        assertTrue(parsed.text().contains("3 个工作日"), "正文要抽出来：" + parsed.text());
        assertTrue(parsed.textLength() > 0);
    }
}
