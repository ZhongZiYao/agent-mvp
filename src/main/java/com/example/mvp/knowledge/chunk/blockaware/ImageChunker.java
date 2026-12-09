package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.ImageBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;

import java.util.List;

/**
 * ★ 站 30：<b>图片块分块器</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/ImageChunker}：
 * 图与它的前导语 / 解释文字同块，检索命中即带图。</p>
 *
 * <p>★ 本站<b>不做图生文</b>（划线了）⇒ 图片块的检索正文只能回落成
 * 图注 / alt 文本 / 链接本身；没有描述的图就是一块几乎没有检索价值的文本
 * —— 但它<b>不能丢</b>（丢了就与原文不符）。</p>
 */
public class ImageChunker implements BlockChunker<ImageBlock> {

    @Override
    public Class<ImageBlock> blockType() {
        return ImageBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(ImageBlock block, ChunkContext ctx) {
        if (block == null) {
            return List.of();
        }
        String text = block.text();
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return List.of(ChunkDraft.of(text, ChunkMetadata.of(ctx.outlinePath(), block.provenance())));
    }
}
