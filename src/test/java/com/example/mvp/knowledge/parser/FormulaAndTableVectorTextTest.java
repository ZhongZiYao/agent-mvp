package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.chunk.ChunkingService;
import com.example.mvp.knowledge.chunk.blockaware.BlockAwareChunkerDispatcher;
import com.example.mvp.knowledge.chunk.blockaware.ChunkPacker;
import com.example.mvp.knowledge.chunk.blockaware.CodeChunker;
import com.example.mvp.knowledge.chunk.blockaware.HeadingChunker;
import com.example.mvp.knowledge.chunk.blockaware.HeadingHandler;
import com.example.mvp.knowledge.chunk.blockaware.HtmlTableChunker;
import com.example.mvp.knowledge.chunk.blockaware.ImageChunker;
import com.example.mvp.knowledge.chunk.blockaware.ListChunker;
import com.example.mvp.knowledge.chunk.blockaware.ParagraphChunker;
import com.example.mvp.knowledge.chunk.blockaware.TableChunker;
import com.example.mvp.knowledge.chunk.model.Chunk;
import com.example.mvp.knowledge.chunk.model.ChunkBudget;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 38：<b>公式必须进向量文本</b> + <b>表格的两个渲染不许改数据</b>。
 *
 * <h3>为什么是这两条</h3>
 * <ul>
 *   <li><b>公式进向量</b>：站 37 曾断言「PDF 里的公式没被识别」⇒ 站 38 查明
 *       <b>那是素材缺陷</b>（公式被做成【位图】，版面分析只能判成 image）；
 *       换成矢量公式后 MinerU 输出的是 LaTeX ⇒ <b>公式必须落到向量文本里</b>，
 *       否则「模型看到了、但检索不到」。</li>
 *   <li><b>两个渲染不许改数据</b>：表格块的展示文本是 markdown 表、向量文本是
 *       「列名: 值」⇒ 两份都是<b>同一批 rows</b> 渲染出来的 ⇒ 单元格值必须一致
 *       （曾经怀疑 KV 渲染把 "-" 变成 "1"，实测是 <b>MinerU 的 OCR 把 "-" 认成了 "1"</b>
 *       —— 渲染层没问题，但这条门禁能守住「渲染层不许改数据」）。</li>
 * </ul>
 */
class FormulaAndTableVectorTextTest {

    /** 真实 MinerU 输出的 markdown 片段（矢量公式 + 表格）。 */
    private static final String MINERU_MARKDOWN = """
            # Refund Settlement Rules

            The table below lists per-channel settlement windows.

            | Channel | Days | Cap |
            | --- | --- | --- |
            | Alipay | 3 | - |
            | Bank card | 5 | - |
            | Wallet | 1 | 1000 |

            Gradient: $\\frac{\\partial \\mathcal{L}}{\\partial w_i} = \\sum_j \\delta_{ij} r_j$

            $$
            \\int_{0}^{\\infty} e^{-x^2} dx = \\frac{\\sqrt{\\pi}}{2}
            $$
            """;

    private static List<Chunk> chunk(String markdown, ChunkBudget budget) {
        ParsedDocument parsed = new MarkdownDocumentParser().parseStructured(
                markdown.getBytes(StandardCharsets.UTF_8), "text/markdown",
                Map.of("sourceFile", "probe.md"));
        List<Block> blocks = parsed.blocks();
        BlockAwareChunkerDispatcher dispatcher = new BlockAwareChunkerDispatcher(
                new HeadingHandler(), new ChunkPacker(),
                List.of(new HeadingChunker(), new ParagraphChunker(), new TableChunker(),
                        new ListChunker(), new CodeChunker(), new ImageChunker(),
                        new HtmlTableChunker()));
        return new ChunkingService(dispatcher).chunk(blocks, budget);
    }

    @Test
    @DisplayName("站38-01：★ 公式（LaTeX）必须同时出现在展示文本与【向量文本】里")
    void formulaReachesVectorText() {
        List<Chunk> chunks = chunk(MINERU_MARKDOWN, new ChunkBudget(200, 25, 50, 3));
        assertTrue(chunks.size() >= 1, "应当切出块");

        boolean inContent = false;
        boolean inVector = false;
        for (Chunk chunk : chunks) {
            inContent |= chunk.content().contains("\\frac");
            inVector |= chunk.embeddingText().contains("\\frac");
        }
        assertTrue(inContent, "展示文本里应当有 LaTeX 公式");
        assertTrue(inVector, "★ 向量文本里必须有 LaTeX 公式（否则检索不到公式）");
    }

    @Test
    @DisplayName("站38-02：★ 表格的两个渲染不许改单元格值（展示表 vs 列名: 值）")
    void tableRenderingsMustAgreeOnCellValues() {
        List<Chunk> chunks = chunk(MINERU_MARKDOWN, new ChunkBudget(200, 25, 50, 3));

        for (Chunk chunk : chunks) {
            String content = chunk.content();
            String vector = chunk.embeddingText();
            if (!content.contains("| Alipay |")) {
                continue;
            }
            assertTrue(vector.contains("Alipay"), "向量文本里应当有这一行");
            // ★ 关键：同一列的每个值在两份文本里必须一一对应（渲染不许改数据）
            //   ⚠️ 不能用 contains("Cap: 1") 判「有没有被改成 1」—— "Cap: 1000" 里也含 "Cap: 1"
            //   ⇒ 必须按行取「列名: 值」的值再逐个比（本站踩过这个坑：假阴性）。
            assertEquals(java.util.List.of("-", "-", "1000"), capValues(vector),
                    "Cap 列的三个值必须与原表一致：" + vector);
            assertEquals(java.util.List.of("3", "5", "1"), daysValues(vector),
                    "Days 列的三个值必须与原表一致：" + vector);
            return;
        }
        // 表格可能被打包进别的块里 —— 只要没有表格块出现就不做断言（但至少要切出块）
        assertTrue(chunks.size() >= 1);
    }

    /** 从「列名: 值」文本里取出某一列的全部值。 */
    private static java.util.List<String> capValues(String vectorText) {
        return columnValues(vectorText, "Cap");
    }

    private static java.util.List<String> daysValues(String vectorText) {
        return columnValues(vectorText, "Days");
    }

    private static java.util.List<String> columnValues(String vectorText, String column) {
        java.util.List<String> values = new java.util.ArrayList<>();
        for (String line : vectorText.split("\n")) {
            int at = line.indexOf(column + ": ");
            if (at < 0) {
                continue;
            }
            String rest = line.substring(at + column.length() + 2);
            int end = rest.indexOf("; ");
            values.add(end < 0 ? rest.trim() : rest.substring(0, end).trim());
        }
        return values;
    }

    @Test
    @DisplayName("站38-03：表格块存在时，展示文本是 markdown 表、向量文本是列名: 值")
    void tableBlockUsesTwoRenderings() {
        List<Chunk> chunks = chunk(MINERU_MARKDOWN, new ChunkBudget(200, 25, 50, 3));
        boolean sawTable = false;
        for (Chunk chunk : chunks) {
            if (chunk.content().contains("| Channel |")) {
                sawTable = true;
                assertTrue(chunk.content().contains("| Alipay | 3 | - |"),
                        "展示文本应当是 markdown 表行：" + chunk.content());
                assertTrue(chunk.embeddingText().contains("Channel: Alipay"),
                        "向量文本应当是「列名: 值」：" + chunk.embeddingText());
            }
        }
        assertTrue(sawTable, "应当切出表格块（markdown 表）");
        assertEquals(1, chunks.stream().filter(c -> c.content().contains("| Channel |")).count(),
                "表格应当整体成块（不被逐行切碎）");
    }
}
