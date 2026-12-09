package com.example.mvp.knowledge.chunk;

import com.example.mvp.knowledge.chunk.model.ChunkBudget;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 30：<b>切块预算配置</b>（prefix {@code mvp.rag.chunk}）。
 *
 * <h3>★ 为什么单独一个 properties（而不是塞进 {@code RagProperties}）</h3>
 * <p>检索侧配置（阈值、权重、topK）与<b>切块</b>是两件事：切块是<b>写侧</b>的决定，
 * 检索是<b>读侧</b>的决定。ragent 也是分开的（{@code ChunkerSettings} vs 检索配置）。
 * 而且切块参数要能整体交给 {@link ChunkBudget}（构造期做区间校验），
 * 单独一个类最省事。</p>
 *
 * <h3>★ 语义（与站 19~29 的 chunk-size / chunk-overlap 不同）</h3>
 * <p>站 19~29 的 {@code chunk-size} 是「框架 TextChunker 按字符硬切」的长度 ⇒
 * 切口会落在句子中间。站 30 起切块由<b>文档结构</b>决定（标题/段落/列表/表格），
 * 这几个参数只决定<b>块有多大</b>与<b>允许超出多少</b>：</p>
 * <ul>
 *   <li>{@code maxChars}：块的目标大小；</li>
 *   <li>{@code overlapChars}：相邻块重叠（只在「整节超出容忍上限、必须节内切」时才起作用）；</li>
 *   <li>{@code rowsPerChunk}：表格每块的数据行上限；</li>
 *   <li>{@code toleranceFactor}：允许超出 maxChars 的倍数（为保完整性，宁可超也不切开语义单元）。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "mvp.rag.chunk")
public record ChunkerProperties(
        Integer maxChars,
        Integer overlapChars,
        Integer rowsPerChunk,
        Integer toleranceFactor) {

    /**
     * 解析成预算。
     *
     * <p>★ 重叠按块大小<b>等比</b>给（maxChars/8，ragent 的口径）而不是照搬一个固定值：
     * 重叠同时是切分器回退寻找句末标点的最大距离，取小了切口会落在句子中间。</p>
     */
    public ChunkBudget resolvedBudget() {
        int max = maxChars == null || maxChars <= 0 ? ChunkBudget.DEFAULT_MAX_CHARS : maxChars;
        int overlap = overlapChars == null || overlapChars < 0
                ? ChunkBudget.defaultOverlapFor(max)
                : Math.min(overlapChars, max - 1);
        int rows = rowsPerChunk == null || rowsPerChunk <= 0
                ? ChunkBudget.DEFAULT_ROWS_PER_CHUNK
                : rowsPerChunk;
        int tolerance = toleranceFactor == null || toleranceFactor < 1
                ? ChunkBudget.DEFAULT_TOLERANCE_FACTOR
                : toleranceFactor;
        return new ChunkBudget(max, overlap, rows, tolerance);
    }
}
