package com.example.mvp.knowledge.block;

/**
 * ★ 站 30：代码块。
 *
 * <p>电商规则库用不到代码块，但解析器（commonmark）本来就会产出它
 * —— 遇到不认识的东西就抛异常（ragent 的纪律）比悄悄拍平更安全。</p>
 */
public record CodeBlock(Provenance provenance, String language, String code) implements Block {

    @Override
    public BlockType type() {
        return BlockType.CODE;
    }

    @Override
    public String text() {
        return code == null ? "" : code;
    }
}
