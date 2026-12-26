package com.example.mvp.knowledge.parser.registry;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import jakarta.annotation.PostConstruct;
import org.apache.tika.Tika;
import org.apache.tika.mime.MimeTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * ★ 站 30：<b>解析器注册表</b> —— (档位 × MIME) ⇒ 解析器。
 *
 * <h3>★ 参照参考实现的
 * {@code rag/src/main/java/com/nageoffer/ai/参考实现/core/parser/registry/ParserRegistry.java}</h3>
 *
 * <h3>查找顺序（四档，全不命中就报错）</h3>
 * <pre>
 *   精确 + 请求档位 → 通配 + 请求档位 → 精确 + FAST → 通配 + FAST → 抛错
 * </pre>
 * <p><b>★ 绝不静默兜底到某个通用解析器</b>：兜底解析器会把 PDF 抽成按视觉行切碎的文本
 * （站 29 实测：3 页政策 PDF ⇒ 18 条碎片），「解析成功但内容是垃圾」
 * 比「解析失败」危险得多 —— 前者会入库，后者至少让上传失败可见。</p>
 *
 * <h3>★ 为什么同一个键被两个解析器认领要启动即失败</h3>
 * <p>路由表在启动期建好，之后只查不改 ⇒ 冲突<b>永远</b>是个装配 bug。
 * 放到启动期炸掉，比在运行期随机命中一个解析器（同样的文件两次入库结果不同）强。</p>
 *
 * <h3>接线</h3>
 * <p>本类不是 {@code @Component}（避免和接线方的 Bean 定义打架），
 * 接线时注册成 Bean 即可：</p>
 * <pre>
 *   &#64;Bean
 *   ParserRegistry parserRegistry(List&lt;StructuredDocumentParser&gt; parsers) {
 *       return new ParserRegistry(parsers);
 *   }
 * </pre>
 * <p>注册成 Bean 后 {@link #selfCheck()} 会由 {@code @PostConstruct} 自动执行。</p>
 */
public class ParserRegistry {

    private static final Logger log = LoggerFactory.getLogger(ParserRegistry.class);

    /** 通配键后缀：{@code text/*} ⇒ 大类前缀 {@code text}。 */
    private static final String WILDCARD_SUFFIX = "/*";

    /**
     * ★ 启动自检清单：<b>对外声明支持的扩展名</b>。
     *
     * <p>★ 为什么落在扩展名而不是 MIME 上：<b>MIME 是探测器的产出</b>，
     * 拿 MIME 校验它自己恒为真；而漏认领一个「没听说过的 MIME」只会静默落到通配兜底 ——
     * 比如 Tika 把 {@code .md} 探成 {@code text/x-web-markdown}（不是 text/markdown！），
     * 没人认领它就会掉进 {@code text/*} 兜底 ⇒ PDF 式的碎文本入库。</p>
     *
     * <p>清单与实际认领的对应关系（用 Tika 探测）：</p>
     * <pre>
     *   .pdf/.doc/.docx/.ppt/.pptx → MinerU（版面解析）
     *   .md/.markdown               → text/x-web-markdown → MarkdownDocumentParser
     *   .txt/.text                  → text/plain            → MarkdownDocumentParser
     *   .csv                        → text/csv              → TikaTextDocumentParser
     *   .html/.htm                  → text/html             → TikaTextDocumentParser
     *   .json                       → application/json      → TikaTextDocumentParser
     *   .xml                        → application/xml       → TikaTextDocumentParser
     * </pre>
     * <p>⚠️ <b>没有 rtf</b>：{@code .rtf} 被 Tika 探成 {@code application/rtf}，
     * TikaTextDocumentParser 认领了它，但它<b>没有对应的自检项</b>
     * —— 对外声明支持的文件类型要跟上传白名单一致，
     * 少声明一个不会漏解析，多声明一个会让「声明支持」这句话失真。</p>
     */
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(
            "pdf", "doc", "docx", "ppt", "pptx",
            "md", "markdown", "txt", "text",
            "csv", "html", "htm", "json", "xml",
            // ★ 站 37：图片也走 MinerU（版面/OCR）—— 服务侧本来就支持
            //   （/v1/models：「PDF/image quality is selected per request via tier」）
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "tif", "tiff");

    /** 精确表：档位 → (全量 MIME ⇒ 解析器)。 */
    private final Map<ParseProfile, Map<String, StructuredDocumentParser>> exact =
            new EnumMap<>(ParseProfile.class);

    /** 通配表：档位 → (MIME 大类前缀 ⇒ 解析器)，如 {@code text}。 */
    private final Map<ParseProfile, Map<String, StructuredDocumentParser>> wildcard =
            new EnumMap<>(ParseProfile.class);

    public ParserRegistry(List<StructuredDocumentParser> parsers) {
        if (parsers == null || parsers.isEmpty()) {
            throw new IllegalStateException("解析器注册表里没有任何解析器 —— 启动期就该失败");
        }
        for (StructuredDocumentParser parser : parsers) {
            Map<ParseProfile, Set<String>> claims = parser.supportedMimeTypes();
            if (claims == null || claims.isEmpty()) {
                throw new IllegalStateException("解析器未声明任何 (MIME × 档位) 认领：" + parser.parserType());
            }
            claims.forEach((profile, mimeTypes) -> register(parser, profile, mimeTypes));
        }
    }

    /** 把一个解析器的认领清单登记进路由表；同一个键被两个解析器认领 ⇒ 抛异常。 */
    private void register(StructuredDocumentParser parser, ParseProfile profile, Set<String> mimeTypes) {
        if (profile == null) {
            throw new IllegalStateException("解析器认领清单里有空档位：" + parser.parserType());
        }
        if (mimeTypes == null || mimeTypes.isEmpty()) {
            throw new IllegalStateException("解析器认领清单里有空 MIME 集合：" + parser.parserType()
                    + "（档位 " + profile.getCode() + "）");
        }
        for (String raw : mimeTypes) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalStateException("解析器认领了空 MIME：" + parser.parserType());
            }
            String mime = raw.trim().toLowerCase(Locale.ROOT);
            boolean isWildcard = mime.endsWith(WILDCARD_SUFFIX);
            String key = isWildcard ? mime.substring(0, mime.length() - WILDCARD_SUFFIX.length()) : mime;
            Map<String, StructuredDocumentParser> table = (isWildcard ? wildcard : exact)
                    .computeIfAbsent(profile, k -> new HashMap<>());
            StructuredDocumentParser previous = table.put(key, parser);
            if (previous != null && previous != parser) {
                throw new IllegalStateException(String.format(
                        "解析器路由键冲突：档位=%s MIME=%s 同时被 %s 与 %s 认领，请显式区分",
                        profile.getCode(), raw, previous.parserType(), parser.parserType()));
            }
        }
    }

    /**
     * ★ 启动自检：对外声明支持的每个扩展名，探测出的 MIME 必须被<b>某个解析器精确认领</b>。
     *
     * <p>不通过 ⇒ 启动失败（抛 {@link IllegalStateException}）。</p>
     */
    @PostConstruct
    public void selfCheck() {
        MimeTypes mimeTypes = MimeTypes.getDefaultMimeTypes();
        Tika tika = new Tika(mimeTypes);
        Map<String, StructuredDocumentParser> fastExact = exact.getOrDefault(ParseProfile.FAST, Map.of());
        List<String> unclaimed = new ArrayList<>();
        for (String extension : new TreeSet<>(SUPPORTED_EXTENSIONS)) {
            String mime = tika.detect("probe." + extension);
            if (!fastExact.containsKey(mime)) {
                unclaimed.add("." + extension + " → " + mime);
            }
        }
        if (!unclaimed.isEmpty()) {
            throw new IllegalStateException("解析器注册表自检失败，以下扩展名探测出的 MIME 无人精确认领，"
                    + "只会落到通配兜底：" + String.join(", ", unclaimed));
        }
        // 非兜底档只认精确 MIME：通配认领没法枚举成具体格式，档位差异会对外不可见
        List<String> illegalWildcards = new ArrayList<>();
        wildcard.forEach((profile, table) -> {
            if (profile != ParseProfile.FAST) {
                table.keySet().forEach(prefix ->
                        illegalWildcards.add(profile.getCode() + " → " + prefix + WILDCARD_SUFFIX));
            }
        });
        if (!illegalWildcards.isEmpty()) {
            throw new IllegalStateException("非兜底档只允许精确 MIME 认领，以下通配认领无法枚举成具体格式："
                    + String.join(", ", illegalWildcards));
        }
        log.info("解析器注册表就绪 精确键={} 通配键={} 自检扩展名={} 全部精确命中",
                countKeys(exact), countKeys(wildcard), SUPPORTED_EXTENSIONS.size());
    }

    /**
     * 按 (MIME × 档位) 查找解析器。
     *
     * @param mimeType 真实 MIME，允许带 {@code ;charset=} 参数
     * @param profile  请求档位（null ⇒ 默认档）
     * @return 命中的解析器；没命中返回空
     */
    public Optional<StructuredDocumentParser> find(String mimeType, ParseProfile profile) {
        String mime = normalize(mimeType);
        if (mime == null) {
            return Optional.empty();
        }
        ParseProfile requested = profile == null ? ParseProfile.defaultProfile() : profile;
        StructuredDocumentParser hit = lookup(mime, requested);
        if (hit == null && requested != ParseProfile.FAST) {
            hit = lookup(mime, ParseProfile.FAST);
        }
        return Optional.ofNullable(hit);
    }

    /**
     * 按 (MIME × 档位) 查找解析器，<b>认不出来就报错</b>。
     *
     * <p>★ 不塞给某个通用解析器产出垃圾文本 —— 这条是站 29 的教训：
     * 「解析成功但内容是碎片」比「解析失败」更难发现。</p>
     */
    public StructuredDocumentParser require(String mimeType, ParseProfile profile) {
        return find(mimeType, profile).orElseThrow(() -> new ClientException(ErrorCode.INVALID_PARAM,
                "未找到 MIME [" + mimeType + "] 在档位 ["
                        + (profile == null ? ParseProfile.defaultProfile() : profile).getCode() + "] 下对应的解析器"));
    }

    /**
     * 该 MIME 是否有任何档位可解析（上传前置拦截用）。
     */
    public boolean canParse(String mimeType) {
        String mime = normalize(mimeType);
        if (mime == null) {
            return false;
        }
        for (ParseProfile profile : ParseProfile.values()) {
            if (lookup(mime, profile) != null) {
                return true;
            }
        }
        return false;
    }

    /** 单档位查找：<b>精确键优先于通配键</b>。 */
    private StructuredDocumentParser lookup(String mime, ParseProfile profile) {
        StructuredDocumentParser hit = exact.getOrDefault(profile, Map.of()).get(mime);
        if (hit != null) {
            return hit;
        }
        int slash = mime.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        return wildcard.getOrDefault(profile, Map.of()).get(mime.substring(0, slash));
    }

    /** MIME 归一：去参数、统一小写。 */
    private static String normalize(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return null;
        }
        String normalized = mimeType.trim().toLowerCase(Locale.ROOT);
        int semicolon = normalized.indexOf(';');
        if (semicolon >= 0) {
            normalized = normalized.substring(0, semicolon).trim();
        }
        return normalized.isEmpty() ? null : normalized;
    }

    private static int countKeys(Map<ParseProfile, Map<String, StructuredDocumentParser>> table) {
        return table.values().stream().mapToInt(Map::size).sum();
    }
}
