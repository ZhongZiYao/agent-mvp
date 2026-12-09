package com.example.mvp.knowledge.chunk;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.chunk.blockaware.BlockAwareChunkerDispatcher;
import com.example.mvp.knowledge.chunk.model.Chunk;
import com.example.mvp.knowledge.chunk.model.ChunkAssembler;
import com.example.mvp.knowledge.chunk.model.ChunkBudget;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;

import java.util.List;

/**
 * ★ 站 30：<b>分块入口</b> —— 解析产出的 Block 列表 → 成品块。
 *
 * <h3>★ 参照 ragent 的 {@code core/chunk/ChunkingService}</h3>
 * <p>★ 只有两个分支，分支依据是<b>预算</b>而不是用户选的策略：
 * 整文档单块，或按 Block 类型分发。</p>
 */
public class ChunkingService {

    private final BlockAwareChunkerDispatcher blockAwareChunkerDispatcher;

    public ChunkingService(BlockAwareChunkerDispatcher blockAwareChunkerDispatcher) {
        this.blockAwareChunkerDispatcher = blockAwareChunkerDispatcher;
    }

    /**
     * 切分为块列表，序号从 0 单调递增，无可切内容时返回空列表。
     *
     * @param blocks 解析产出的块
     * @param budget 分块预算，整文档模式由 {@link ChunkBudget#isWholeDocument()} 表达
     */
    public List<Chunk> chunk(List<Block> blocks, ChunkBudget budget) {
        if (budget.isWholeDocument()) {
            return wholeDocument(blocks);
        }
        return blockAwareChunkerDispatcher.dispatch(blocks, budget);
    }

    /** 整文档单块：把所有块渲染成一段文本。 */
    private List<Chunk> wholeDocument(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        StringBuilder sb = new StringBuilder();
        for (Block block : blocks) {
            String text = block.text();
            if (text == null || text.isBlank()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            sb.append(text);
        }
        String whole = sb.toString().strip();
        if (whole.isEmpty()) {
            return List.of();
        }
        ChunkMetadata metadata = ChunkMetadata.empty();
        return List.of(ChunkAssembler.assemble(0, ChunkDraft.of(whole, metadata)));
    }
}
