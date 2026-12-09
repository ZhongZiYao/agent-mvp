package com.example.mvp.knowledge.parser;

import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.AutoDetectParserConfig;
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

    /** 抽取文本的长度上限（防「一个 10 MB 文件抽出 200 MB 文本」把内存打爆）。 */
    private static final int MAX_STRING_LENGTH = 200_000;
    /** 单次解析的时限（秒）—— 解析器遇到畸形文件可能卡死，不能把消费者线程占住。 */
    private static final int PARSE_TIMEOUT_SECONDS = 30;

    private final Tika tika = new Tika();
    /**
     * ★ 解析器加固（上传是【不可信输入】）：
     * <ul>
     *   <li>{@code maximumCompressionRatio} —— zip 炸弹防护（解压比上限）；</li>
     *   <li>{@code maximumDepth} / {@code maximumPackageEntryDepth} —— 嵌套文档深度上限；</li>
     *   <li>{@link #MAX_STRING_LENGTH} —— 抽取文本的长度上限（配合 BodyContentHandler）；</li>
     *   <li>{@link #PARSE_TIMEOUT_SECONDS} —— 单次解析的时限（畸形文件不能占住消费者线程）。</li>
     * </ul>
     * ⚠️ 残余风险：Tika 自身的解析器 CVE —— 用【版本锁定】（3.2.3）+ 文件大小上限兜底，
     *   真正的修法是跟着 Tika 升版本。
     */
    private final AutoDetectParserConfig parserConfig = new AutoDetectParserConfig();
    private final AutoDetectParser parser = new AutoDetectParser();

    public TikaDocumentParser() {
        // zip 炸弹：解压比上限（超过就判为异常文档）
        parserConfig.setMaximumCompressionRatio(100L);
        // 嵌套文档深度上限（doc 里套 doc）
        parserConfig.setMaximumDepth(10);
        parserConfig.setMaximumPackageEntryDepth(10);
        parser.setAutoDetectParserConfig(parserConfig);
    }
    /** 解析跑在独立线程上 ⇒ 能给它一个超时（卡死的解析器不能占住 MQ 消费者）。 */
    private final java.util.concurrent.ExecutorService executor =
            java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "tika-parser");
                thread.setDaemon(true);   // 守护线程：不拖住 JVM 退出
                return thread;
            });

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
        // ★ 加超时：畸形文件（zip 炸弹、坏 PDF）可能让解析器卡很久 ⇒ 不能占住消费者线程
        java.util.concurrent.Future<ParsedDocument> future =
                executor.submit(() -> doParse(content, mimeType));
        try {
            return future.get(PARSE_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw new IllegalStateException("文档解析超时（>" + PARSE_TIMEOUT_SECONDS + "s）");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("文档解析失败：" + e.getMessage(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("文档解析被中断");
        }
    }

    /** 真正干活的解析（跑在独立线程上）。 */
    private ParsedDocument doParse(InputStream content, String mimeType) {
        try {
            Metadata metadata = new Metadata();
            if (mimeType != null && !mimeType.isBlank()) {
                metadata.set(Metadata.CONTENT_TYPE, mimeType);
            }
            BodyContentHandler handler = new BodyContentHandler(MAX_STRING_LENGTH);
            ParseContext context = new ParseContext();
            parser.parse(content, handler, metadata, context);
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
