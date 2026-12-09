package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.ParagraphBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;
import com.example.mvp.knowledge.chunk.text.TextSplitter;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 30：<b>段落块分块器</b> —— 优先整段保留，超出容忍上限才降级切。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/ParagraphChunker}：
 * 切分一律委托 {@link TextSplitter}（由它做边界回溯与文本归一化），
 * 本类不自行按下标截断。</p>
 */
public class ParagraphChunker implements BlockChunker<ParagraphBlock> {

    @Override
    public Class<ParagraphBlock> blockType() {
        return ParagraphBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(ParagraphBlock block, ChunkContext ctx) {
        if (block == null || block.text() == null || block.text().isBlank()) {
            return List.of();
        }
        int overlap = ctx.budget().overlapChars();
        // 先按容忍上限量一次：切不动说明整段撑得住；量出多片才退回块大小重切
        List<String> pieces = TextSplitter.split(block.text(), ctx.budget().toleranceChars(), overlap);
        if (pieces.size() > 1) {
            pieces = TextSplitter.split(block.text(), ctx.budget().maxChars(), overlap);
        }
        if (pieces.isEmpty()) {
            return List.of();
        }

        ChunkMetadata metadata = ChunkMetadata.of(ctx.outlinePath(), block.provenance());
        List<ChunkDraft> result = new ArrayList<>(pieces.size());
        for (String piece : pieces) {
            result.add(ChunkDraft.of(piece, metadata));
        }
        // ★ 只有【真被切成多片】才标记为「一片」——
        //   没被切开的段落若也标记，打包器就不敢把它并进所在节里（碎块再也回不来）。
        return result.size() > 1 ? ChunkDraft.pieces(result) : result;
    }
}
