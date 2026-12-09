package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.ListBlock;
import com.example.mvp.knowledge.chunk.model.ChunkDraft;
import com.example.mvp.knowledge.chunk.model.ChunkMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 30：<b>列表块分块器</b> —— 按渲染后的字符体量把列表项贪心分组，绝不从项中间切断。
 *
 * <h3>★ 参照 ragent 的 {@code core/chunk/blockaware/ListChunker}</h3>
 * <p>★ <b>度量取字符而非项数</b>：项数是体量的坏代理 ——
 * 十几条词条的清单合起来两百来字，按项数切开后打包器又原样并回来，
 * 只在正文里留下一串多余空行。</p>
 */
public class ListChunker implements BlockChunker<ListBlock> {

    @Override
    public Class<ListBlock> blockType() {
        return ListBlock.class;
    }

    @Override
    public List<ChunkDraft> chunk(ListBlock block, ChunkContext ctx) {
        if (block == null || block.items() == null || block.items().isEmpty()) {
            return List.of();
        }
        List<String> items = block.items();
        ChunkMetadata metadata = ChunkMetadata.of(ctx.outlinePath(), block.provenance());

        // 整份清单撑得住容忍上限就不切 —— 切开后「要交哪些材料」这类问题只能召回半份
        int budget = Math.max(1, renderedLength(block) <= ctx.budget().toleranceChars()
                ? ctx.budget().toleranceChars()
                : ctx.budget().maxChars());

        List<ChunkDraft> result = new ArrayList<>();
        int start = 0;
        int cost = 0;
        for (int i = 0; i < items.size(); i++) {
            // 加一算项间换行；单项自身超预算时独立成块，硬切只会把词条腰斩
            int itemCost = renderItem(block, i, items.get(i)).length() + 1;
            if (i > start && cost + itemCost > budget) {
                result.add(buildDraft(block, items.subList(start, i), start, metadata));
                start = i;
                cost = 0;
            }
            cost += itemCost;
        }
        result.add(buildDraft(block, items.subList(start, items.size()), start, metadata));
        // ★ 只有【真被切成多片】才标记为「一片」⇒ 打包时不会被并回别的内容
        return result.size() > 1 ? ChunkDraft.pieces(result) : result;
    }

    /** 一块列表：逐项一行（有序列表保留编号）。 */
    private ChunkDraft buildDraft(ListBlock block, List<String> items, int startIndex,
                                  ChunkMetadata metadata) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(renderItem(block, startIndex + i, items.get(i)));
        }
        return ChunkDraft.of(sb.toString(), metadata);
    }

    /** 列表项的渲染文本（有序列表带编号）。 */
    private String renderItem(ListBlock block, int index, String text) {
        String body = text == null ? "" : text.trim();
        if (!block.ordered()) {
            return body;
        }
        return (index + 1) + ". " + body;
    }

    /** 渲染后的整体量（含项间换行），用于判断切不切。 */
    private int renderedLength(ListBlock block) {
        int len = 0;
        List<String> items = block.items();
        for (int i = 0; i < items.size(); i++) {
            len += renderItem(block, i, items.get(i)).length() + 1;
        }
        return len;
    }
}
