package com.example.mvp.knowledge.parser.registry;

import com.example.mvp.core.exception.ClientException;
import com.example.mvp.knowledge.parser.MarkdownDocumentParser;
import com.example.mvp.knowledge.parser.ParsedDocument;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import com.example.mvp.knowledge.parser.TikaTextDocumentParser;
import com.example.mvp.knowledge.parser.mineru.MinerUClient;
import com.example.mvp.knowledge.parser.mineru.MinerUPollingExecutor;
import com.example.mvp.knowledge.parser.mineru.MinerUProperties;
import com.example.mvp.knowledge.parser.mineru.MinerUResultUnpacker;
import com.example.mvp.knowledge.parser.mineru.MinerUDocumentParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>解析器注册表</b>的语义用例。
 *
 * <h3>三条纪律各钉一条用例</h3>
 * <ul>
 *   <li>路由键冲突 ⇒ 启动即失败（不等到运行期随机命中）；</li>
 *   <li>认不出来 ⇒ 报错，<b>不静默兜底</b>（兜底解析器会把 PDF 碎成一片）；</li>
 *   <li>启动自检：对外声明支持的扩展名必须被<b>精确认领</b>。</li>
 * </ul>
 */
class ParserRegistryTest {

    /** 只用于构造路由表的假解析器。 */
    private static final class FakeParser implements StructuredDocumentParser {

        private final String type;
        private final Map<ParseProfile, Set<String>> claims;

        FakeParser(String type, Map<ParseProfile, Set<String>> claims) {
            this.type = type;
            this.claims = claims;
        }

        @Override
        public String parserType() {
            return type;
        }

        @Override
        public Map<ParseProfile, Set<String>> supportedMimeTypes() {
            return claims;
        }

        @Override
        public ParsedDocument parseStructured(byte[] content, String mimeType, Map<String, Object> options) {
            return ParsedDocument.empty();
        }
    }

    private static FakeParser fake(String type, ParseProfile profile, String... mimes) {
        return new FakeParser(type, Map.of(profile, Set.of(mimes)));
    }

    @Test
    @DisplayName("站30-14：同一个键被两个解析器认领 ⇒ 建表即失败")
    void duplicateClaimFailsFast() {
        FakeParser first = fake("first", ParseProfile.FAST, "text/plain");
        FakeParser second = fake("second", ParseProfile.FAST, "text/plain");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new ParserRegistry(List.of(first, second)));
        assertTrue(error.getMessage().contains("冲突"), error.getMessage());
    }

    @Test
    @DisplayName("站30-15：认不出来的 MIME ⇒ 报错，不静默兜底到通用解析器")
    void unknownMimeFailsInsteadOfFallingBack() {
        ParserRegistry registry = new ParserRegistry(
                List.of(fake("only", ParseProfile.FAST, "text/plain")));

        assertTrue(registry.find("application/zip", ParseProfile.FAST).isEmpty());
        assertFalse(registry.canParse("application/zip"));
        assertThrows(ClientException.class, () -> registry.require("application/zip", ParseProfile.FAST));
    }

    @Test
    @DisplayName("站30-16：通配键 text/* 能兜住没人认领的 text/ 长尾")
    void wildcardCatchesTextLongTail() {
        FakeParser wildcard = fake("wild", ParseProfile.FAST, "text/*");
        ParserRegistry registry = new ParserRegistry(List.of(wildcard));

        assertSame(wildcard, registry.find("text/tab-separated-values", ParseProfile.FAST).orElseThrow());
        assertTrue(registry.canParse("text/tab-separated-values"));
    }

    @Test
    @DisplayName("站30-17：精确键优先于通配键")
    void exactBeatsWildcard() {
        FakeParser exact = fake("exact", ParseProfile.FAST, "text/plain");
        FakeParser wildcard = fake("wild", ParseProfile.FAST, "text/*");
        ParserRegistry registry = new ParserRegistry(List.of(exact, wildcard));

        assertSame(exact, registry.find("text/plain", ParseProfile.FAST).orElseThrow());
        assertSame(wildcard, registry.find("text/csv", ParseProfile.FAST).orElseThrow());
    }

    @Test
    @DisplayName("站30-18：查找顺序 = 精确+请求档 → 通配+请求档 → 精确+FAST → 通配+FAST")
    void lookupOrder() {
        FakeParser fast = fake("fast", ParseProfile.FAST, "application/pdf");
        FakeParser fidelity = fake("fidelity", ParseProfile.FIDELITY, "application/pdf");
        ParserRegistry registry = new ParserRegistry(List.of(fast, fidelity));

        // 请求档位命中 ⇒ 用请求档位的
        assertSame(fidelity, registry.find("application/pdf", ParseProfile.FIDELITY).orElseThrow());
        // 请求档位没认领 ⇒ 回落到 FAST
        assertSame(fast, registry.find("application/pdf", ParseProfile.FAST).orElseThrow());

        FakeParser onlyFast = fake("only-fast", ParseProfile.FAST, "application/msword");
        ParserRegistry fallbackRegistry = new ParserRegistry(List.of(onlyFast));
        assertSame(onlyFast, fallbackRegistry.find("application/msword", ParseProfile.FIDELITY).orElseThrow(),
                "请求档位没人认领时回落到 FAST，而不是报错");
    }

    @Test
    @DisplayName("站30-19：★ 启动自检 —— 声明支持但无人精确认领 ⇒ 自检失败")
    void selfCheckFailsWhenSomethingIsUnclaimed() {
        // 只认领 text/plain：.pdf / .docx / .csv / .html … 全都无人认领
        ParserRegistry registry = new ParserRegistry(
                List.of(fake("only", ParseProfile.FAST, "text/plain")));

        IllegalStateException error = assertThrows(IllegalStateException.class, registry::selfCheck);
        assertTrue(error.getMessage().contains("自检失败"), error.getMessage());
        assertTrue(error.getMessage().contains(".pdf"), error.getMessage());
    }

    @Test
    @DisplayName("站30-20：★ 启动自检 —— 真实解析器集合全部命中")
    void selfCheckPassesWithRealParsers() {
        MinerUProperties properties = new MinerUProperties();
        MinerUClient client = new MinerUClient(properties);
        MinerUPollingExecutor polling = new MinerUPollingExecutor(client, properties);
        try {
            MinerUDocumentParser mineru = new MinerUDocumentParser(
                    client, polling, new MinerUResultUnpacker(), properties);
            ParserRegistry registry = new ParserRegistry(List.of(
                    new MarkdownDocumentParser(),
                    new TikaTextDocumentParser(),
                    mineru));

            assertDoesNotThrow(registry::selfCheck);
        } finally {
            polling.shutdown();
        }
    }

    @Test
    @DisplayName("站30-21：MIME 归一 —— 带 charset 参数也认")
    void normalizesMimeParameters() {
        FakeParser parser = fake("only", ParseProfile.FAST, "text/plain");
        ParserRegistry registry = new ParserRegistry(List.of(parser));

        assertSame(parser, registry.find("text/plain; charset=UTF-8", ParseProfile.FAST).orElseThrow());
        assertSame(parser, registry.require("TEXT/PLAIN", ParseProfile.FAST));
    }

    /**
     * ★ 站 37：<b>图片 MIME 要被 MinerU 认领</b>。
     *
     * <p>★ 为什么要补：自建 MinerU 服务本来就支持图片
     * （{@code /v1/models}：「PDF/image quality is selected per request via tier」），
     * 但我们的解析器只认领了 pdf/doc/ppt ⇒ <b>上传图片会被「暂不支持的文件类型」拒掉</b>，
     * 能力在服务侧有、管线里没接。</p>
     */
    @Test
    @DisplayName("站37-01：★ 图片 MIME 被 MinerU 认领（png/jpg/gif/webp/bmp/tiff）")
    void imageMimeTypesAreClaimedByMineru() {
        MinerUProperties properties = new MinerUProperties();
        MinerUClient client = new MinerUClient(properties);
        MinerUPollingExecutor polling = new MinerUPollingExecutor(client, properties);
        try {
            MinerUDocumentParser mineru = new MinerUDocumentParser(
                    client, polling, new MinerUResultUnpacker(), properties);
            ParserRegistry registry = new ParserRegistry(List.of(
                    new MarkdownDocumentParser(),
                    new TikaTextDocumentParser(),
                    mineru));

            for (String mime : List.of("image/png", "image/jpeg", "image/gif",
                    "image/webp", "image/bmp", "image/tiff")) {
                assertTrue(registry.canParse(mime), "应当能解析图片：" + mime);
                assertSame(mineru, registry.require(mime, ParseProfile.FAST),
                        "图片应当由 MinerU 版面解析处理（不是 Tika 文本路）：" + mime);
            }
            // ★ 启动自检也要过：声明支持的图片扩展名必须被精确认领（否则应用起不来）
            assertDoesNotThrow(registry::selfCheck);
        } finally {
            polling.shutdown();
        }
    }
}
