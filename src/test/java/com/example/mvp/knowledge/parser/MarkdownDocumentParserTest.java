package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.BlockType;
import com.example.mvp.knowledge.block.CodeBlock;
import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.block.HtmlTableBlock;
import com.example.mvp.knowledge.block.ImageBlock;
import com.example.mvp.knowledge.block.ListBlock;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.block.TableBlock;
import org.apache.tika.Tika;
import org.apache.tika.mime.MimeTypes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>Markdown 结构化解析</b>的语义用例（本地跑，不联网）。
 *
 * <h3>最要紧的一条</h3>
 * <p>「一块是什么」必须由<b>文档结构</b>决定：标题是标题、表格是表格、列表是列表 ——
 * 这正是站 29「按空行分段当规则行」被否掉之后要拿回来的东西。</p>
 */
class MarkdownDocumentParserTest {

    private final MarkdownDocumentParser parser = new MarkdownDocumentParser();

    private ParsedDocument parse(String markdown) {
        return parser.parseStructured(markdown.getBytes(StandardCharsets.UTF_8),
                "text/x-web-markdown", Map.of("sourceFile", "policy.md"));
    }

    @Test
    @DisplayName("站30-01：标题带层级、段落按段产出")
    void headingAndParagraph() {
        ParsedDocument parsed = parse("## 退款规则\n\n退款审核通过后 3 个工作日到账。\n");

        assertEquals(2, parsed.blocks().size());
        HeadingBlock heading = assertInstanceOf(HeadingBlock.class, parsed.blocks().get(0));
        assertEquals(BlockType.HEADING, heading.type());
        assertEquals(2, heading.level());
        assertEquals("退款规则", heading.text());
        assertEquals("policy.md", heading.provenance().sourceFile());

        ParagraphBlock paragraph = assertInstanceOf(ParagraphBlock.class, parsed.blocks().get(1));
        assertEquals("退款审核通过后 3 个工作日到账。", paragraph.text());
    }

    @Test
    @DisplayName("站30-02：有序 / 无序列表各产一个 ListBlock（列表项里的段落不单独产出）")
    void lists() {
        ParsedDocument parsed = parse("- 满 7 天\n- 满 15 天\n\n1. 第一步\n2. 第二步\n");

        assertEquals(2, parsed.blocks().size());
        ListBlock bullet = assertInstanceOf(ListBlock.class, parsed.blocks().get(0));
        assertEquals(false, bullet.ordered());
        assertEquals(List.of("满 7 天", "满 15 天"), bullet.items());

        ListBlock ordered = assertInstanceOf(ListBlock.class, parsed.blocks().get(1));
        assertEquals(true, ordered.ordered());
        assertEquals(List.of("第一步", "第二步"), ordered.items());
    }

    @Test
    @DisplayName("站30-03：GFM 表格 ⇒ 结构化 TableBlock（表头 + 数据行）")
    void gfmTable() {
        ParsedDocument parsed = parse("| 项目 | 期限 |\n| --- | --- |\n| 退款 | 3 天 |\n| 换货 | 7 天 |\n");

        assertEquals(1, parsed.blocks().size());
        TableBlock table = assertInstanceOf(TableBlock.class, parsed.blocks().get(0));
        assertEquals(BlockType.TABLE, table.type());
        assertEquals(List.of("项目", "期限"), table.headers());
        assertEquals(2, table.rows().size());
        assertEquals(List.of("退款", "3 天"), table.rows().get(0));
    }

    @Test
    @DisplayName("站30-04：围栏代码 / 缩进代码 ⇒ CodeBlock")
    void codeBlocks() {
        ParsedDocument parsed = parse("```java\nint a = 1;\n```\n\n    indented code\n");

        assertEquals(2, parsed.blocks().size());
        CodeBlock fenced = assertInstanceOf(CodeBlock.class, parsed.blocks().get(0));
        assertEquals("java", fenced.language());
        assertEquals("int a = 1;", fenced.code());

        CodeBlock indented = assertInstanceOf(CodeBlock.class, parsed.blocks().get(1));
        assertEquals(null, indented.language());
        assertTrue(indented.code().contains("indented code"));
    }

    @Test
    @DisplayName("站30-05：HTML 表格 ⇒ HtmlTableBlock；其余 HTML ⇒ 段落（不丢内容）")
    void htmlBlocks() {
        ParsedDocument parsed = parse("<table><tr><td>3 天</td></tr></table>\n\n<div>提示</div>\n");

        assertEquals(2, parsed.blocks().size());
        HtmlTableBlock table = assertInstanceOf(HtmlTableBlock.class, parsed.blocks().get(0));
        assertEquals(BlockType.HTML_TABLE, table.type());
        assertTrue(table.html().startsWith("<table"));

        ParagraphBlock paragraph = assertInstanceOf(ParagraphBlock.class, parsed.blocks().get(1));
        assertTrue(paragraph.text().contains("提示"));
    }

    @Test
    @DisplayName("站30-06：独占一行的图片 ⇒ ImageBlock（url 是原样地址，描述留空）")
    void standaloneImage() {
        ParsedDocument parsed = parse("![政策示意图](images/pic.png)\n");

        assertEquals(1, parsed.blocks().size());
        ImageBlock image = assertInstanceOf(ImageBlock.class, parsed.blocks().get(0));
        assertEquals(BlockType.IMAGE, image.type());
        assertEquals("images/pic.png", image.url());
        assertEquals("image/png", image.mime());
        assertEquals("政策示意图", image.caption());
        // ★ 本项目不做图生文 ⇒ description 恒为空
        assertEquals(null, image.description());
    }

    @Test
    @DisplayName("站30-07：认领清单里有 Tika 探测 .md 的真实 MIME（text/x-web-markdown）")
    void claimsMarkdownMimeTypes() {
        String detected = new Tika(MimeTypes.getDefaultMimeTypes()).detect("probe.md");

        assertEquals("text/x-web-markdown", detected, "Tika 探测 .md 的实际 MIME");
        assertTrue(parser.supportedMimeTypes().get(
                        com.example.mvp.knowledge.parser.registry.ParseProfile.FAST).contains(detected),
                "探测出来的 MIME 必须被认领，否则会掉进 text/* 兜底");
    }

    @Test
    @DisplayName("站30-08：空内容 ⇒ 空文档而不是异常")
    void emptyContent() {
        ParsedDocument parsed = parser.parseStructured(new byte[0], "text/x-web-markdown", Map.of());

        assertTrue(parsed.blocks().isEmpty());
        assertNotNull(parsed.metadata());
    }

    @Test
    @DisplayName("站30-09：块顺序保持文档顺序")
    void keepsDocumentOrder() {
        List<Block> blocks = parse("# 标题\n\n正文\n\n- 项一\n").blocks();

        assertEquals(3, blocks.size());
        assertEquals(BlockType.HEADING, blocks.get(0).type());
        assertEquals(BlockType.PARAGRAPH, blocks.get(1).type());
        assertEquals(BlockType.LIST, blocks.get(2).type());
    }
}
