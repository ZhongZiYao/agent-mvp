package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.CodeBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;
import com.example.mvp.knowledge.chunk.text.TextSplitter;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 30：<b>代码块分块器</b> —— 按行切。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/CodeChunker}：
 * 真代码文件本身也可能远超预算，单块顶穿嵌入模型输入上限会被静默截断、尾部等于没入库。</p>
 */
public class CodeChunker implements BlockChunker<CodeBlock> {

    @Override
    public Class<CodeBlock> blockType() {
        return CodeBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(CodeBlock block, ChunkContext ctx) {
        if (block == null || block.code() == null || block.code().isBlank()) {
            return List.of();
        }
        List<String> pieces = TextSplitter.split(block.code(), ctx.budget().maxChars(),
                ctx.budget().overlapChars());
        ChunkMetadata metadata = ChunkMetadata.of(ctx.outlinePath(), block.provenance());
        List<ChunkDraft> result = new ArrayList<>(pieces.size());
        for (String piece : pieces) {
            result.add(ChunkDraft.of(piece, metadata));
        }
        return result.size() > 1 ? ChunkDraft.pieces(result) : result;
    }
}
