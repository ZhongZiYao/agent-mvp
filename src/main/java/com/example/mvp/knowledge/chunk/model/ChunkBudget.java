package com.example.mvp.knowledge.chunk.model;

/**
 * ★ 站 30：<b>分块预算</b> —— 用户唯一可配的分块自由度。
 *
 * <p>参照 ragent 的 {@code core/chunk/model/ChunkBudget}：
 * <b>切法由文档结构唯一决定</b>，用户只控制体量与冗余度；
 * per-Block 的细粒度参数（列表项上限等）不对外暴露，保持为各 chunker 的内部常量。</p>
 *
 * @param maxChars        目标块大小（字符）；上限 8192（嵌入模型输入长度的保守值）
 * @param overlapChars    相邻块重叠字符数，必须 &lt; maxChars
 * @param rowsPerChunk    表格类每块包含的数据行上限
 * @param toleranceFactor 为保完整性允许超出 maxChars 的倍数（默认 3）
 */
public record ChunkBudget(int maxChars, int overlapChars, int rowsPerChunk, int toleranceFactor) {

    /** 重叠默认取块大小的几分之一。 */
    public static final int OVERLAP_DIVISOR = 8;

    /** 默认块大小：1024。 */
    public static final int DEFAULT_MAX_CHARS = 1024;

    /** 默认表格行数上限。 */
    public static final int DEFAULT_ROWS_PER_CHUNK = 50;

    /** 默认容忍倍数。 */
    public static final int DEFAULT_TOLERANCE_FACTOR = 3;

    /** 容忍倍数上限。 */
    public static final int TOLERANCE_FACTOR_LIMIT = 8;

    /** 块大小上限（真正的硬约束是嵌入模型的输入长度）。 */
    public static final int MAX_CHARS_LIMIT = 8192;

    /** 表格每块行数上限。 */
    public static final int ROWS_PER_CHUNK_LIMIT = 1000;

    /** 整篇不分块的哨兵值。 */
    private static final int WHOLE_DOCUMENT = Integer.MAX_VALUE;

    public ChunkBudget {
        if (maxChars <= 0) {
            throw new IllegalArgumentException("maxChars 必须 > 0，实际 " + maxChars);
        }
        // 整篇不分块按定义就是「不给预算」，两条上限对它不适用
        if (maxChars != WHOLE_DOCUMENT) {
            if (maxChars > MAX_CHARS_LIMIT) {
                throw new IllegalArgumentException("maxChars 不得超过 " + MAX_CHARS_LIMIT + "，实际 " + maxChars);
            }
            if (rowsPerChunk > ROWS_PER_CHUNK_LIMIT) {
                throw new IllegalArgumentException("rowsPerChunk 不得超过 " + ROWS_PER_CHUNK_LIMIT
                        + "，实际 " + rowsPerChunk);
            }
        }
        if (overlapChars < 0 || overlapChars >= maxChars) {
            throw new IllegalArgumentException("overlapChars 必须落在 [0, maxChars) 区间，实际 " + overlapChars);
        }
        if (rowsPerChunk <= 0) {
            throw new IllegalArgumentException("rowsPerChunk 必须 > 0，实际 " + rowsPerChunk);
        }
        if (toleranceFactor < 1 || toleranceFactor > TOLERANCE_FACTOR_LIMIT) {
            throw new IllegalArgumentException("toleranceFactor 必须落在 [1, " + TOLERANCE_FACTOR_LIMIT
                    + "] 区间，实际 " + toleranceFactor);
        }
    }

    /** 三参构造：容忍倍数取默认值。 */
    public ChunkBudget(int maxChars, int overlapChars, int rowsPerChunk) {
        this(maxChars, overlapChars, rowsPerChunk, DEFAULT_TOLERANCE_FACTOR);
    }

    /**
     * 给定块大小对应的默认重叠。
     *
     * <p>重叠不只为冗余，它同时是切分器回退寻找句末标点的<b>最大距离</b>，
     * 取小了切口会落在句子中间 ⇒ 按块大小等比给。</p>
     */
    public static int defaultOverlapFor(int maxChars) {
        return Math.max(0, Math.min(maxChars - 1, maxChars / OVERLAP_DIVISOR));
    }

    /** 系统默认预算：全局唯一一份默认值。 */
    public static ChunkBudget defaults() {
        return new ChunkBudget(DEFAULT_MAX_CHARS, defaultOverlapFor(DEFAULT_MAX_CHARS), DEFAULT_ROWS_PER_CHUNK);
    }

    /** 整文档不切分：全文作为单块。 */
    public static ChunkBudget wholeDocument() {
        return new ChunkBudget(WHOLE_DOCUMENT, 0, WHOLE_DOCUMENT);
    }

    /**
     * 为保完整性允许撑到的字符数：{@code maxChars} 是<b>目标</b>而非硬上限
     * —— 切开语义单元的代价高于超出目标。
     */
    public int toleranceChars() {
        return isWholeDocument() ? WHOLE_DOCUMENT : Math.min(maxChars * toleranceFactor, MAX_CHARS_LIMIT);
    }

    /** 是否整篇不分块。 */
    public boolean isWholeDocument() {
        return maxChars == WHOLE_DOCUMENT;
    }
}
