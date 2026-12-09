package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;

import java.util.List;

/**
 * ★ 站 30：<b>标题块分块器</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/HeadingChunker}：
 * 标题自身成一条草稿（内容就是标题原文），并被标记为 {@code heading=true}
 * —— 打包时用它<b>切节</b>（相邻两个标题之间是一节）。</p>
 *
 * <p>★ 标题的文字要留在内容里：它是文档自己的原文，而且正是靠它，
 * 装配时才能判断「这一级标题正文里已经有了」⇒ 不会把章节名连写两遍。</p>
 */
public class HeadingChunker implements BlockChunker<HeadingBlock> {

    @Override
    public Class<HeadingBlock> blockType() {
        return HeadingBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(HeadingBlock block, ChunkContext ctx) {
        if (block == null || block.text() == null || block.text().isBlank()) {
            return List.of();
        }
        // ★ 上下文里的 outlinePath 已包含自己（调度器先更新路径再分发）
        return List.of(ChunkDraft.heading(block.text(),
                ChunkMetadata.of(ctx.outlinePath(), block.provenance())));
    }
}
