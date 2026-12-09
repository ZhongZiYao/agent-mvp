package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;

import java.util.List;

/**
 * ★ 站 30：<b>按块类型分块的接口</b>。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/BlockChunker}：
 * 注册键是 Block 的<b>精确 Class</b>，分块器与块类型一一对应；
 * 找不到 chunker 就抛异常（不静默跳过）—— 否则「某类内容没被切进去」这种问题
 * 只会表现为「召不回来」，极难查。</p>
 *
 * @param <B> 本分块器处理的块类型
 */
public interface BlockChunker<B extends Block> {

    /** 注册键：本 chunker 处理的 Block 类型。 */
    Class<B> blockType();

    /**
     * 把单个 Block 切分为若干草稿（可能为空）。
     *
     * <p>★ 切与不切的判据全类型统一：整块撑得住 {@code toleranceChars} 就不切，
     * 超出才按块大小降级切分，且<b>切点一律落在结构边界</b>（行、表格行、列表项、句末）上。</p>
     */
    List<ChunkDraft> chunk(B block, ChunkContext ctx);
}
