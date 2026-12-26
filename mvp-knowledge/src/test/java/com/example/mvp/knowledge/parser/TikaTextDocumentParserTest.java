package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.block.BlockType;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>Tika 纯文本长尾解析</b>的语义用例。
 *
 * <h3>边界比功能更要紧</h3>
 * <p>本解析器<b>只</b>服务没有结构的文本长尾；PDF / Word / PPT 一旦落到它手上，
 * 就会变成站 29 实测过的「18 条碎片」⇒ 认领清单里出现这三个 MIME 就是 bug。</p>
 */
class TikaTextDocumentParserTest {

    private final TikaTextDocumentParser parser = new TikaTextDocumentParser();

    @Test
    @DisplayName("站30-10：按空行分段，每段一个 ParagraphBlock")
    void splitsByBlankLine() {
        ParsedDocument parsed = parser.parseStructured(
                "第一段内容。\n\n第二段内容。\n\n第三段内容。\n".getBytes(StandardCharsets.UTF_8),
                "text/plain", Map.of("sourceFile", "note.txt"));

        assertEquals(3, parsed.blocks().size());
        for (var block : parsed.blocks()) {
            ParagraphBlock paragraph = assertInstanceOf(ParagraphBlock.class, block);
            assertEquals(BlockType.PARAGRAPH, paragraph.type());
            assertEquals("note.txt", paragraph.provenance().sourceFile());
        }
        assertEquals("第一段内容。", parsed.blocks().get(0).text());
    }

    @Test
    @DisplayName("站30-11：Tika 没有的解析器（application/json）⇒ 按 UTF-8 解码而不是判死")
    void fallsBackToUtf8WhenTikaHasNoParser() {
        ParsedDocument parsed = parser.parseStructured(
                "{\"rule\":\"退款 3 个工作日\"}".getBytes(StandardCharsets.UTF_8),
                "application/json", Map.of());

        assertEquals(1, parsed.blocks().size());
        assertTrue(parsed.blocks().get(0).text().contains("退款 3 个工作日"));
    }

    @Test
    @DisplayName("站30-12：HTML 正文抽成文本（结构信息丢失是这类格式的固有代价）")
    void extractsHtmlText() {
        ParsedDocument parsed = parser.parseStructured(
                "<html><body><p>退款说明</p><p>到账说明</p></body></html>".getBytes(StandardCharsets.UTF_8),
                "text/html", Map.of());

        assertFalse(parsed.blocks().isEmpty());
        String joined = parsed.blocks().stream().map(b -> b.text()).reduce("", (a, b) -> a + b);
        assertTrue(joined.contains("退款说明"), "正文要抽出来：" + joined);
        assertTrue(joined.contains("到账说明"), "正文要抽出来：" + joined);
    }

    @Test
    @DisplayName("站30-13：认领清单 = 文本长尾 + text/* 通配；★ 不认领 PDF / Word / PPT")
    void claimsOnlyTextLongTail() {
        Set<String> claims = parser.supportedMimeTypes().get(ParseProfile.FAST);

        assertTrue(claims.contains("text/*"), "text/ 长尾要能兜住");
        assertTrue(claims.contains("text/html"));
        assertTrue(claims.contains("text/csv"));
        assertTrue(claims.contains("application/json"));
        assertTrue(claims.contains("application/xml"));

        // ★ 版面类格式绝不能落到这里（那是被否定的做法）
        List<String> forbidden = List.of(
                "application/pdf",
                "application/msword",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.ms-powerpoint",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        for (String mime : forbidden) {
            assertFalse(claims.contains(mime), "不该认领 " + mime);
        }
    }
}
