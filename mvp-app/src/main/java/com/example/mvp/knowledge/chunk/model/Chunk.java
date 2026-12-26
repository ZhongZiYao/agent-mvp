package com.example.mvp.knowledge.chunk.model;

/**
 * ★ 站 30：<b>成品块</b>（可直接向量化 / 入库）。
 *
 * @param chunkId       块 id（同一文档内唯一）
 * @param index        块序号（从 0 递增）
 * @param content      展示文本（原貌）
 * @param embeddingText 向量文本（章节路径 + 正文）—— ★ 只存在于这一处，重建向量必须用它
 * @param metadata     块元数据
 */
public record Chunk(String chunkId, int index, String content, String embeddingText, ChunkMetadata metadata) {

    public Chunk {
        metadata = metadata == null ? ChunkMetadata.empty() : metadata;
    }
}
