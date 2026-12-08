package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 19：RAG（向量检索）的装配参数。
 *
 * <p><b>为什么维度是配置而不是写死的</b>：向量表的列维度必须与 embedding 模型的
 * 输出维度<b>完全一致</b>，否则 pgvector 直接拒写（这是好事，比静默错配强）。
 * 本站用本地 Ollama 的 bge-m3（【实测】1024 维）⇒ 默认 1024。
 * 换 embedding 模型 ⇒ 这里和向量表的迁移要一起改。</p>
 *
 * @param enabled         是否启用向量检索（关掉则退回关键词直查）
 * @param baseUrl         本地 embedding 服务地址（Ollama）
 * @param model           embedding 模型名
 * @param dimensions      向量维度（必须与向量表的列维度一致）
 * @param table           向量表名
 * @param topK            召回条数（默认）
 * @param scoreThreshold  相似度阈值（低于它的召回视为「没命中」）
 * @param scoreMargin     相对阈值（只保留与首名相差在它以内的分块）
 * @param chunkSize       切块长度（字符）
 * @param chunkOverlap    相邻分块的重叠长度（字符）
 */
@ConfigurationProperties(prefix = "mvp.rag")
public record RagProperties(
        Boolean enabled,
        String baseUrl,
        String model,
        Integer dimensions,
        String table,
        Integer topK,
        Double scoreThreshold,
        Double scoreMargin,
        Integer chunkSize,
        Integer chunkOverlap) {

    private static final boolean DEFAULT_ENABLED = true;
    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:11434";
    private static final String DEFAULT_MODEL = "bge-m3:latest";
    private static final int DEFAULT_DIMENSIONS = 1024;
    private static final String DEFAULT_TABLE = "cs_knowledge_vector";
    private static final int DEFAULT_TOP_K = 3;
    /**
     * 默认相似度阈值。
     *
     * <p>【实测，本项目 4 条政策的语料】相关问法的首位相似度 ≥ 0.67
     * （最弱的「到账」0.673，最强的「退款的钱多久能到账」0.820），
     * 无关问法（今天天气怎么样）最高只有 0.382 ⇒ 0.5~0.65 都是干净的。
     * 取 0.6 留一点余量。</p>
     *
     * <p>⚠️ 这是<b>本语料</b>上的测量值，换语料要重新量 —— 阈值不是普适常数。</p>
     */
    private static final double DEFAULT_SCORE_THRESHOLD = 0.6;
    /**
     * 默认相对阈值（score margin）：<b>只保留与首名相似度相差在它以内的分块</b>。
     *
     * <p>【实测，本项目 4 条政策的语料】问「退款的钱多久能到账」时：
     * 首名（退款到账时间）0.82，而退货时限/运费险规则也有 0.67 ——
     * <b>跨政策的相似度基线就有 0.67</b>（同属售后域）⇒ 绝对阈值分不开「答案」与
     * 「主题相邻」，<b>差值（0.15）才分得开</b>。</p>
     *
     * <p>⚠️ 这是<b>本语料</b>上的测量值，换语料要重新量 —— 它不是普适常数。</p>
     */
    private static final double DEFAULT_SCORE_MARGIN = 0.10;

    private static final int DEFAULT_CHUNK_SIZE = 300;
    private static final int DEFAULT_CHUNK_OVERLAP = 50;

    public boolean resolvedEnabled() {
        return enabled == null || enabled;
    }

    public String resolvedBaseUrl() {
        return baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl;
    }

    public String resolvedModel() {
        return model == null || model.isBlank() ? DEFAULT_MODEL : model;
    }

    public int resolvedDimensions() {
        return dimensions == null || dimensions <= 0 ? DEFAULT_DIMENSIONS : dimensions;
    }

    public String resolvedTable() {
        return table == null || table.isBlank() ? DEFAULT_TABLE : table;
    }

    public int resolvedTopK() {
        return topK == null || topK <= 0 ? DEFAULT_TOP_K : topK;
    }

    public double resolvedScoreThreshold() {
        return scoreThreshold == null ? DEFAULT_SCORE_THRESHOLD : scoreThreshold;
    }

    public double resolvedScoreMargin() {
        return scoreMargin == null || scoreMargin < 0 ? DEFAULT_SCORE_MARGIN : scoreMargin;
    }

    public int resolvedChunkSize() {
        return chunkSize == null || chunkSize <= 0 ? DEFAULT_CHUNK_SIZE : chunkSize;
    }

    public int resolvedChunkOverlap() {
        if (chunkOverlap == null || chunkOverlap < 0) {
            return DEFAULT_CHUNK_OVERLAP;
        }
        // ⚠️ 框架的 TextChunker 会拒绝「overlap ≥ chunk size」——
        //   【实测】它抛 IllegalArgumentException("Overlap size must be less than chunk size")。
        //   配置写错时不能让整轮入库失败 ⇒ 这里夹到 chunkSize-1。
        return Math.min(chunkOverlap, resolvedChunkSize() - 1);
    }
}
