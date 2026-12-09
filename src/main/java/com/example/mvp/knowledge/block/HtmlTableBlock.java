package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：HTML 表格块。
 *
 * <p>MinerU 抽出来的表格是原始 HTML（commonmark 把它归成 HtmlBlock）
 * ⇒ 必须<b>单独拎出来</b>：落成段落会被按字符硬切、断面停在标签中间。</p>
 */
public record HtmlTableBlock(Provenance provenance, String html) implements Block {

    @Override
    public BlockType type() {
        return BlockType.HTML_TABLE;
    }

    @Override
    public String text() {
        return html == null ? "" : html;
    }
}
