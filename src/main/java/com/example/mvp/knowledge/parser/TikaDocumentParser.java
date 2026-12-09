package com.example.mvp.knowledge.parser;

import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.Locale;
import java.util.Set;

/**
 * ★ 站 28：<b>Tika 实现</b>（多格式 → 纯文本）。
 *
 * <h3>能处理哪些类型</h3>
 * <p>文本类：txt / md / csv / html / xml；
 * 二进制类：pdf / docx / xlsx / pptx（靠 parsers-standard-package 带的解析器）。
 * <b>⚠️ 不做版面还原</b>：只抽纯文本 —— 本站的知识是「一条规则一行」的文本形态，
 * 表格的单元格顺序还原对本项目没有价值（要还原得走 ragent 那套块类型派发，成本高、收益低）。</p>
 *
 * <h3>⚠️ 为什么用 {@code AutoDetectParser} 而不是逐个格式的 Parser</h3>
 * <p>Tika 的 AutoDetectParser 会按 metadata 选具体解析器 ⇒ 一份代码覆盖全部格式；
 * 代价是它<b>不认识就抛</b> ⇒ 我们用 {@link #canParse(String)} 先做一道白名单，
 * 避免「存了文件才发现解析不了」。</p>
 */
public class TikaDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(TikaDocumentParser.class);

    /**
     * 支持的 MIME 白名单。
     *
     * <p>★ 为什么用白名单而不是「Tika 说能解析就能」：
     * <b>不可解析的类型必须在存文件之前就被拒</b>（不留孤儿文档）。
     * Tika 的检测能力比它的解析器覆盖广（有些类型能 detect 但没有 parser）⇒ 自己列。</p>
     */
    private static final Set<String> SUPPORTED = Set.of(
            "text/plain",
            "text/markdown",
            // ★ 实测：Tika 识别 .md 文件给的是 text/x-web-markdown（不是 text/markdown）
            "text/x-web-markdown",
            "text/x-markdown",
            "text/html",
            "text/csv",
            "text/xml",
            "application/xml",
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation");

    private final Tika tika = new Tika();
    private final AutoDetectParser parser = new AutoDetectParser();

    @Override
    public boolean canParse(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return false;
        }
        String normalized = normalize(mimeType);
        if (SUPPORTED.contains(normalized)) {
            return true;
        }
        // 有些类型带参数（如 text/plain; charset=UTF-8）⇒ 取主类型再判一次
        int semicolon = normalized.indexOf(';');
        if (semicolon > 0) {
            return SUPPORTED.contains(normalized.substring(0, semicolon).trim());
        }
        // 办公文档的 OOXML 变体（docx/xlsx/pptx 的宏启用变体等）
        return normalized.startsWith("application/vnd.openxmlformats-officedocument");
    }

    @Override
    public ParsedDocument parse(InputStream content, String mimeType) {
        try {
            Metadata metadata = new Metadata();
            if (mimeType != null && !mimeType.isBlank()) {
                metadata.set(Metadata.CONTENT_TYPE, mimeType);
            }
            BodyContentHandler handler = new BodyContentHandler(-1);
            parser.parse(content, handler, metadata, new ParseContext());
            String text = handler.toString();
            String detected = metadata.get(Metadata.CONTENT_TYPE);
            return new ParsedDocument(text, detected == null ? mimeType : detected, text.length());
        } catch (Exception e) {
            throw new IllegalStateException("文档解析失败：" + e.getMessage(), e);
        }
    }

    /** ★ MIME 归一：去掉参数、统一小写（PG 的存储与比较都按这个口径）。 */
    public static String normalize(String mimeType) {
        if (mimeType == null) {
            return "";
        }
        String value = mimeType.trim().toLowerCase(Locale.ROOT);
        int semicolon = value.indexOf(';');
        return semicolon > 0 ? value.substring(0, semicolon).trim() : value;
    }

    /** 按文件名猜 MIME（上传时浏览器给的 type 常常不可信 ⇒ 用文件名 + 内容一起判）。 */
    public String detect(byte[] head, String filename) {
        try {
            return tika.detect(head, filename == null ? "" : filename);
        } catch (Exception e) {
            log.debug("[knowledge] MIME 识别失败：{}", e.getMessage());
            return "application/octet-stream";
        }
    }
}
