package com.example.mvp.knowledge.parser.mineru;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.BlockType;
import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.block.ImageBlock;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.block.TableBlock;
import com.example.mvp.knowledge.parser.ParsedDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>MinerU 结果解包</b>的语义用例（自造 zip，不联网）。
 *
 * <h3>★ 两条与 ragent 不同的期望</h3>
 * <ul>
 *   <li>图片块的 url 是 <b>zip 内路径</b>（不是资产桶公开 URL）—— 本项目没有资产桶改写；</li>
 *   <li>图片块的 description 为空 —— 本项目没有图生文。</li>
 * </ul>
 */
class MinerUResultUnpackerTest {

    private static final String MARKDOWN = """
            # 政策标题

            正文一段，说明退款到账时间。

            | 项目 | 期限 |
            | --- | --- |
            | 退款 | 3 天 |

            ![示意图](images/pic.png)
            """;

    private final MinerUResultUnpacker unpacker = new MinerUResultUnpacker();

    private static byte[] buildZip(String markdown, String imageEntry) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("policy.md"));
            zip.write(markdown.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(imageEntry));
            zip.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("站30-27：zip 里的一份 markdown ⇒ 标题 / 段落 / 表格 / 图片")
    void unpacksMarkdownIntoBlocks() throws IOException {
        ParsedDocument parsed = unpacker.unpack(buildZip(MARKDOWN, "images/pic.png"), "policy.pdf");

        List<Block> blocks = parsed.blocks();
        assertEquals(4, blocks.size());

        HeadingBlock heading = assertInstanceOf(HeadingBlock.class, blocks.get(0));
        assertEquals(BlockType.HEADING, heading.type());
        assertEquals(1, heading.level());
        assertEquals("政策标题", heading.text());
        assertEquals("policy.pdf", heading.provenance().sourceFile());

        ParagraphBlock paragraph = assertInstanceOf(ParagraphBlock.class, blocks.get(1));
        assertTrue(paragraph.text().contains("退款到账时间"));

        TableBlock table = assertInstanceOf(TableBlock.class, blocks.get(2));
        assertEquals(BlockType.TABLE, table.type());
        assertEquals(List.of("项目", "期限"), table.headers());
        assertEquals(List.of(List.of("退款", "3 天")), table.rows());

        ImageBlock image = assertInstanceOf(ImageBlock.class, blocks.get(3));
        assertEquals(BlockType.IMAGE, image.type());
        // ★ url 是 zip 内路径（本项目没有资产桶改写）
        assertEquals("images/pic.png", image.url());
        assertEquals("image/png", image.mime());
        assertEquals("示意图", image.caption());
        // ★ 没有图生文 ⇒ description 留空
        assertNull(image.description());
    }

    @Test
    @DisplayName("站30-28：元信息记下 markdown 条目与图片数量（排障用）")
    void recordsMetadata() throws IOException {
        ParsedDocument parsed = unpacker.unpack(buildZip(MARKDOWN, "images/pic.png"), "policy.pdf");

        assertEquals("mineru", parsed.metadata().get("parser"));
        assertEquals("policy.md", parsed.metadata().get("markdownEntry"));
        assertEquals(1, parsed.metadata().get("images"));
        assertEquals(4, parsed.metadata().get("blocks"));
    }

    @Test
    @DisplayName("站30-29：zip 里没有 markdown ⇒ 明确报错（不产出空文档糊弄过去）")
    void missingMarkdownFails() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("images/pic.png"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
        byte[] zipBytes = out.toByteArray();

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> unpacker.unpack(zipBytes, "policy.pdf"));
        assertTrue(error.getMessage().contains("markdown"), error.getMessage());
    }
}
