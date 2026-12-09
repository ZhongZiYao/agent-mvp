package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：段落块。
 *
 * <p>「一段」是文档里最常见的语义单位：一句完整的话 / 一小段话。
 * 站 29 实测的病根（PDF 被按视觉行切成 18 条碎片）就是<b>没有这一层</b>。</p>
 */
public record ParagraphBlock(Provenance provenance, String text) implements Block {

    @Override
    public BlockType type() {
        return BlockType.PARAGRAPH;
    }
}
