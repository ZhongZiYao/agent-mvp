package com.example.mvp.knowledge.block;

import java.util.List;

/**
 * ★ 站 30：标题块（带层级）。
 *
 * <p>标题块是<b>章节路径</b>的来源：分块时用它更新 outline，
 * 后面的正文块带着「自己属于哪一节」往下走，装配时补进向量文本。</p>
 */
public record HeadingBlock(Provenance provenance, int level, String text) implements Block {

    @Override
    public BlockType type() {
        return BlockType.HEADING;
    }
}
