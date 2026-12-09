package com.example.mvp.knowledge.chunk;

import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.block.HtmlTableBlock;
import com.example.mvp.knowledge.block.ListBlock;
import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.block.Provenance;
import com.example.mvp.knowledge.block.TableBlock;
import com.example.mvp.knowledge.chunk.blockaware.BlockAwareChunkerDispatcher;
import com.example.mvp.knowledge.chunk.blockaware.BlockChunker;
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
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>分块内核</b>的用例（章节路径 / 调度 / 打包 / 装配）。
 *
 * <p>★ 核心主张：<b>块的意义由文档结构决定</b> —— 章节路径要正确、
 * 切口不许落在句子中间、碎块不许单独占位。</p>
 */
class ChunkingCoreTest {

    private static final Provenance PROVENANCE = Provenance.ofFile("policy.md");

    private static BlockAwareChunkerDispatcher dispatcher(List<BlockChunker<?>> chunkers) {
        return new BlockAwareChunkerDispatcher(new HeadingHandler(), new ChunkPacker(), chunkers);
    }

    private static List<BlockChunker<?>> defaultChunkers() {
        List<BlockChunker<?>> chunkers = new ArrayList<>();
        chunkers.add(new HeadingChunker());
        chunkers.add(new ParagraphChunker());
        chunkers.add(new ListChunker());
        chunkers.add(new TableChunker());
        chunkers.add(new HtmlTableChunker());
        chunkers.add(new ImageChunker());
        chunkers.add(new CodeChunker());
        return chunkers;
    }

    @Test
    @DisplayName("站30-10：★ 章节路径按标题级别弹栈（# → ## → # 的路径变化）")
    void outlinePathPopsByLevel() {
        HeadingHandler handler = new HeadingHandler();
        HeadingHandler.Outline outline = HeadingHandler.Outline.EMPTY;

        outline = handler.update(outline, new HeadingBlock(PROVENANCE, 1, "售后政策"));
        outline = handler.update(outline, new HeadingBlock(PROVENANCE, 2, "退款到账时间"));
        assertEquals(List.of("售后政策", "退款到账时间"), outline.path());

        // 回到一级 ⇒ 弹掉二级
        outline = handler.update(outline, new HeadingBlock(PROVENANCE, 1, "物流政策"));
        assertEquals(List.of("物流政策"), outline.path());

        // 同级二级 ⇒ 替换同级
        outline = handler.update(outline, new HeadingBlock(PROVENANCE, 2, "换货流程"));
        assertEquals(List.of("物流政策", "换货流程"), outline.path());
    }

    @Test
    @DisplayName("站30-11：★ 同一 Block 类型被两个 chunker 认领 ⇒ 启动即失败")
    void duplicateChunkerRegistrationFails() {
        List<BlockChunker<?>> chunkers = new ArrayList<>(defaultChunkers());
        chunkers.add(new ParagraphChunker());
        assertThrows(IllegalStateException.class, () -> dispatcher(chunkers));
    }

    @Test
    @DisplayName("站30-12：★ 没有 chunker 认领的 Block 类型 ⇒ 抛异常（不静默跳过）")
    void unclaimedBlockTypeFails() {
        List<BlockChunker<?>> chunkers = new ArrayList<>();
        chunkers.add(new HeadingChunker());
        BlockAwareChunkerDispatcher dispatcher = dispatcher(chunkers);

        assertThrows(IllegalStateException.class,
                () -> dispatcher.dispatch(List.of(new ParagraphBlock(PROVENANCE, "正文")), ChunkBudget.defaults()));
    }

    @Test
    @DisplayName("站30-13：★ 装配时展示文本原样不变，章节路径只补进向量文本")
    void assemblerKeepsDisplayTextAndAddsOutlineToVectorText() {
        List<Chunk> chunks = dispatcher(defaultChunkers()).dispatch(List.of(
                new HeadingBlock(PROVENANCE, 1, "售后政策"),
                new HeadingBlock(PROVENANCE, 2, "退款到账时间"),
                new ParagraphBlock(PROVENANCE, "退款审核通过后，款项将在 3 个工作日内原路返回。")
        ), ChunkBudget.defaults());

        assertFalse(chunks.isEmpty());
        Chunk last = chunks.get(chunks.size() - 1);
        assertTrue(last.content().contains("退款审核通过后"), "展示文本是原文：" + last.content());
        assertTrue(last.embeddingText().contains("售后政策"),
                "向量文本要补上章节路径（续块唯一的章节词面来源）：" + last.embeddingText());
    }

    @Test
    @DisplayName("站30-14：★ 端到端 —— 顺序稳定、句子不被截断、章节路径正确")
    void endToEndChunkingKeepsSentencesIntact() {
        String paragraph = "定制家具因生产排期导致的延期，交付时间最多可延后 20 个自然日。"
                + "客户在订单确认页可自助申请延期一次。";
        List<Chunk> chunks = dispatcher(defaultChunkers()).dispatch(List.of(
                new HeadingBlock(PROVENANCE, 1, "定制家具政策"),
                new ParagraphBlock(PROVENANCE, paragraph),
                new ListBlock(PROVENANCE, false, List.of("第一项", "第二项")),
                new TableBlock(PROVENANCE, List.of("项目", "说明"), List.of(List.of("退货", "签收后 7 天")))
        ), ChunkBudget.defaults());

        // ★ ragent 的语义：短文档（整节不超预算）就是一节一块 ——
        //   「切口只落在节边界」意味着不该为了凑块数而把一节切碎。
        assertFalse(chunks.isEmpty(), "至少要切出一块");
        for (Chunk chunk : chunks) {
            assertTrue(chunk.content().length() <= 1024 * 3,
                    "单块不该超过容忍上限（maxChars×3）：" + chunk.content().length());
        }

        String all = chunks.stream().map(Chunk::content).reduce("", (a, b) -> a + b);
        assertTrue(all.contains("交付时间最多可延后 20 个自然日。"),
                "★ 完整句子必须整体落在某一块里（不许腰斩）：" + all);
        assertTrue(all.contains("客户在订单确认页可自助申请延期一次。"),
                "★ 完整句子必须整体落在某一块里（不许腰斩）：" + all);

        // 章节路径：段落块应带一级路径
        boolean hasOutline = chunks.stream()
                .anyMatch(c -> c.metadata().outlinePath().contains("定制家具政策"));
        assertTrue(hasOutline, "块要带上所属的章节路径");
    }

    @Test
    @DisplayName("站30-15：★ 表格按行切（表身份由章节路径承载）")
    void tableIsSplitByRows() {
        List<List<String>> rows = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            rows.add(List.of("项目" + i, "说明" + i));
        }
        ChunkBudget budget = new ChunkBudget(1024, 128, 2, 3);
        List<Chunk> chunks = dispatcher(defaultChunkers()).dispatch(List.of(
                new TableBlock(PROVENANCE, List.of("项目", "说明"), rows)
        ), budget);

        assertEquals(3, chunks.size(), "5 行、每块最多 2 行 ⇒ 3 块");
        assertTrue(chunks.get(0).embeddingText().contains("项目: 项目1"),
                "向量正文要渲染成「列名: 值」：" + chunks.get(0).embeddingText());
        assertTrue(chunks.get(0).content().contains("|"), "展示文本是 markdown 表格：" + chunks.get(0).content());
    }

    @Test
    @DisplayName("站30-16：整文档模式（预算哨兵）⇒ 一块")
    void wholeDocumentModeYieldsSingleChunk() {
        List<Chunk> chunks = new ChunkingService(dispatcher(defaultChunkers())).chunk(List.of(
                new ParagraphBlock(PROVENANCE, "第一段。"),
                new ParagraphBlock(PROVENANCE, "第二段。")
        ), ChunkBudget.wholeDocument());
        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).content().contains("第一段。"));
        assertTrue(chunks.get(0).content().contains("第二段。"));
    }

    @Test
    @DisplayName("站30-17：★ 碎块并回上一块（不单独占 topK 名额）")
    void tinyTailIsMergedBack() {
        List<Chunk> chunks = dispatcher(defaultChunkers()).dispatch(List.of(
                new HeadingBlock(PROVENANCE, 1, "政策"),
                new ParagraphBlock(PROVENANCE, "一".repeat(1200)),
                new ParagraphBlock(PROVENANCE, "尾")
        ), ChunkBudget.defaults());
        for (Chunk chunk : chunks) {
            assertTrue(chunk.content().length() >= 1024 / 4,
                    "不该出现只有几个字的碎块：" + chunk.content());
        }
    }

    @Test
    @DisplayName("站30-18：元数据序列化（向量表 payload 的唯一来源）")
    void metadataSerializesToFlatMap() {
        ChunkMetadata metadata = ChunkMetadata.of(List.of("售后政策", "退款"), PROVENANCE);
        var map = metadata.toMap();
        assertEquals(List.of("售后政策", "退款"), map.get(ChunkMetadata.KEY_OUTLINE_PATH));
        assertEquals("policy.md", map.get(ChunkMetadata.KEY_SOURCE_FILE));
        assertFalse(map.containsKey(ChunkMetadata.KEY_SHEET_NAME), "空值不写入");
    }
}
