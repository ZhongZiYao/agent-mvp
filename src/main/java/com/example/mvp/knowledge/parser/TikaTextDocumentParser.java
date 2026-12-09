package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.block.Provenance;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.AutoDetectParserConfig;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 30：<b>纯文本长尾解析器</b>（Tika 抽纯文本 ⇒ 按空行分段 ⇒ 段落块）。
 *
 * <h3>★ 边界：只认领「文本长尾」，明确不认领 PDF / Word / PPT</h3>
 * <p>那三类走 {@code MinerUDocumentParser}（版面解析）。<b>绝不能让它们落到这里</b> ——
 * Tika 抽 PDF 只会得到一堆按视觉行切开的碎片（站 29 实测：3 页政策 PDF ⇒ 18 条碎片，
 * 句子被拦腰截断），那正是「按空行分段当规则行」的老毛病。</p>
 *
 * <h3>★ 为什么这里允许按空行分段</h3>
 * <p>因为这些格式<b>本来就没有结构</b>（html / json / xml / csv / rtf 的正文是平的），
 * 空行是它们唯一可用的分段线索；结构化的格式（md / pdf / docx）一律走各自的解析器。
 * 这是「按 MIME 路由到专门的解析器」的意义：<b>能用结构的绝不用猜的</b>。</p>
 *
 * <p>★ 参照 ragent 的 {@code core/parser/TikaDocumentParser.java}：同样是
 * 「Tika 抽纯文本 ⇒ 分段」，但 ragent 那份是<b>兜底解析器</b>（什么 MIME 都收），
 * 本项目把它的角色收窄成<b>文本长尾专用</b>，兜底交给注册表的通配键。</p>
 */
public class TikaTextDocumentParser implements StructuredDocumentParser {

    private static final Logger log = LoggerFactory.getLogger(TikaTextDocumentParser.class);

    /** 抽取文本的长度上限（防「一个 10 MB 文件抽出 200 MB 文本」把内存打爆）。 */
    private static final int MAX_STRING_LENGTH = 500_000;

    /**
     * 认领清单（FAST 档）。
     *
     * <p>★ 精确项与通配项都要有，缺一不可：</p>
     * <ul>
     *   <li><b>精确项</b>（{@code text/html}、{@code text/csv}、{@code application/json} …）
     *       —— 注册表的启动自检按「精确认领」校验扩展名，只有通配项会被判为漏认领；</li>
     *   <li><b>通配项</b>（{@code text/*}）—— text/ 长尾兜底
     *       （{@code text/tab-separated-values} 之类没人认领的类型不至于直接失败）。</li>
     * </ul>
     *
     * <p>⚠️ <b>这里没有 PDF / Word / PPT</b>：它们归 MinerU。</p>
     */
    private static final Set<String> CLAIMED = Set.of(
            "text/html",
            "text/csv",
            "application/json",
            "application/xml",
            "application/xhtml+xml",
            "application/rtf",
            "text/*");

    private final AutoDetectParserConfig parserConfig = new AutoDetectParserConfig();
    private final AutoDetectParser parser = new AutoDetectParser();

    public TikaTextDocumentParser() {
        // zip 炸弹防护（解压比上限）
        parserConfig.setMaximumCompressionRatio(100L);
        // 嵌套文档深度上限
        parserConfig.setMaximumDepth(10);
        parserConfig.setMaximumPackageEntryDepth(10);
        parser.setAutoDetectParserConfig(parserConfig);
    }

    @Override
    public String parserType() {
        return "tika-text";
    }

    @Override
    public Map<ParseProfile, Set<String>> supportedMimeTypes() {
        return Map.of(ParseProfile.FAST, CLAIMED);
    }

    @Override
    public ParsedDocument parseStructured(byte[] content, String mimeType, Map<String, Object> options) {
        String mime = mimeType == null ? "" : mimeType;
        if (content == null || content.length == 0) {
            return ParsedDocument.of(List.of(), Map.of(
                    "parser", parserType(),
                    "mimeType", mime,
                    "blocks", 0));
        }

        String text = extractText(content, mime);
        // ★ 先洗一遍：BOM / 行尾空白 / 三个以上空行都会让分段数忽多忽少
        String cleaned = TextCleanupUtil.cleanup(text);

        Provenance provenance = Provenance.ofFile(extractSourceFile(options));
        List<Block> blocks = new ArrayList<>();
        for (String segment : cleaned.split("\n{2,}")) {
            String trimmed = segment.strip();
            if (!trimmed.isEmpty()) {
                blocks.add(new ParagraphBlock(provenance, trimmed));
            }
        }

        return ParsedDocument.of(blocks, Map.of(
                "parser", parserType(),
                "mimeType", mime,
                "blocks", blocks.size()));
    }

    /**
     * 抽纯文本。
     *
     * <p>★ 兜底：Tika 对某些类型<b>没有解析器</b>（实测 {@code application/json}
     * 在 Tika 3.2.3 的标准包里没有对应模块）⇒ {@link TikaException}。
     * 这类格式本来就是文本 ⇒ 直接按 UTF-8 解码，
     * <b>不能让「Tika 不认识这个类型」把整篇文档判死</b>（那是可用性问题，不是格式问题）。</p>
     */
    private String extractText(byte[] content, String mimeType) {
        try {
            Metadata metadata = new Metadata();
            if (!mimeType.isBlank()) {
                metadata.set(Metadata.CONTENT_TYPE, mimeType);
            }
            BodyContentHandler handler = new BodyContentHandler(MAX_STRING_LENGTH);
            parser.parse(new ByteArrayInputStream(content), handler, metadata, new ParseContext());
            return handler.toString();
        } catch (TikaException e) {
            log.debug("[knowledge] Tika 无解析器（{}），改按 UTF-8 解码", mimeType);
            return new String(content, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Tika 文本解析失败：" + e.getMessage(), e);
        }
    }

    private static String extractSourceFile(Map<String, Object> options) {
        if (options == null) {
            return "";
        }
        Object value = options.get("sourceFile");
        return value == null ? "" : value.toString();
    }

    /** MIME 归一：去参数、统一小写（注册表与本解析器用同一个口径）。 */
    public static String normalize(String mimeType) {
        if (mimeType == null) {
            return "";
        }
        String value = mimeType.trim().toLowerCase(Locale.ROOT);
        int semicolon = value.indexOf(';');
        return semicolon > 0 ? value.substring(0, semicolon).trim() : value;
    }
}
