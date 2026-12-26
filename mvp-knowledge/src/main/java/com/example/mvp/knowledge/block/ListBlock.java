package com.example.mvp.knowledge.block;

import java.util.List;

/**
 * ★ 站 30：列表块（有序 / 无序）。
 *
 * <p>列表单立一块而不是拍平成段落：切分时<b>按列表项切</b>，
 * 切点落在项与项之间 ⇒ 检索命中的是完整的一条，而不是半条。</p>
 */
public record ListBlock(Provenance provenance, boolean ordered, List<String> items) implements Block {

    public ListBlock {
        items = items == null ? List.of() : List.copyOf(items);
    }

    @Override
    public BlockType type() {
        return BlockType.LIST;
    }

    @Override
    public String text() {
        return String.join("\n", items);
    }
}
