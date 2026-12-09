package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.block.Block;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 30：结构化解析的产物 —— <b>块列表 + 解析元信息</b>。
 *
 * @param blocks   解析出来的块（保持文档顺序）
 * @param metadata 解析器的自述（parser 名、mimeType、块数……），供排障与入库留痕
 */
public record ParsedDocument(List<Block> blocks, Map<String, Object> metadata) {

    public ParsedDocument {
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    /** 只有块。 */
    public static ParsedDocument of(List<Block> blocks) {
        return new ParsedDocument(blocks, Map.of());
    }

    /** 块 + 元信息。 */
    public static ParsedDocument of(List<Block> blocks, Map<String, Object> metadata) {
        return new ParsedDocument(blocks, metadata);
    }

    /** 空文档。 */
    public static ParsedDocument empty() {
        return new ParsedDocument(List.of(), Map.of());
    }
}
