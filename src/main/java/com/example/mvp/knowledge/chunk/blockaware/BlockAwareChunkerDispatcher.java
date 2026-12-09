package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.HeadingBlock;
import com.example.mvp.knowledge.chunk.model.Chunk;
import com.example.mvp.knowledge.chunk.model.ChunkAssembler;
import com.example.mvp.knowledge.chunk.model.ChunkBudget;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 30：<b>分块调度器</b> —— Block 类型 → chunker 查表分发。
 *
 * <h3>★ 参照 ragent 的 {@code core/chunk/blockaware/BlockAwareChunkerDispatcher}</h3>
 * <p>★ <b>标题先更新章节路径再照常分发</b>，于是它拿到的是含自己在内的路径，
 * 与其后正文同节而自然同块；流程固定为
 * <b>分发产草稿 → 按节打包 → 统一装配</b>
 * （装配留在末端是因为向量文本要拼章节前缀，而打包只能发生在拼前缀之前）。</p>
 *
 * <p>★ <b>同一类型被两个 chunker 认领时启动即失败</b>；
 * <b>没有 chunker 认领的 Block 类型直接抛异常</b> ——
 * 静默跳过只会表现为「那部分内容召不回来」，极难查。</p>
 */
public class BlockAwareChunkerDispatcher {

    private final HeadingHandler headingHandler;
    private final ChunkPacker chunkPacker;
    private final Map<Class<? extends Block>, BlockChunker<?>> registry;

    public BlockAwareChunkerDispatcher(HeadingHandler headingHandler,
                                       ChunkPacker chunkPacker,
                                       List<BlockChunker<?>> chunkers) {
        this.headingHandler = headingHandler;
        this.chunkPacker = chunkPacker;
        Map<Class<? extends Block>, BlockChunker<?>> table = new HashMap<>();
        for (BlockChunker<?> chunker : chunkers) {
            BlockChunker<?> previous = table.put(chunker.blockType(), chunker);
            if (previous != null) {
                throw new IllegalStateException(String.format(
                        "Block 分块器注册冲突：类型=%s 同时被 %s 与 %s 认领",
                        chunker.blockType().getSimpleName(),
                        previous.getClass().getSimpleName(), chunker.getClass().getSimpleName()));
            }
        }
        this.registry = Map.copyOf(table);
    }

    /** 把 Block 列表切分为有序块，序号从 0 单调递增。 */
    public List<Chunk> dispatch(List<Block> blocks, ChunkBudget budget) {
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }

        HeadingHandler.Outline outline = HeadingHandler.Outline.EMPTY;
        List<ChunkDraft> drafts = new ArrayList<>();
        for (Block block : blocks) {
            if (block instanceof HeadingBlock heading) {
                outline = headingHandler.update(outline, heading);
            }
            drafts.addAll(chunkOne(block, ChunkContext.of(outline.path(), budget)));
        }

        return ChunkAssembler.assembleAll(chunkPacker.pack(drafts, budget));
    }

    @SuppressWarnings("unchecked")
    private List<ChunkDraft> chunkOne(Block block, ChunkContext ctx) {
        BlockChunker<Block> chunker = (BlockChunker<Block>) registry.get(block.getClass());
        if (chunker == null) {
            throw new IllegalStateException("没有 chunker 认领 Block 类型：" + block.getClass().getName());
        }
        return chunker.chunk(block, ctx);
    }
}
