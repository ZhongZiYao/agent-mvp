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
 * @param chunkSize       ★ 站 30 起【已废弃】：切块参数迁到 {@code ChunkerProperties}
 *                        （{@code mvp.rag.chunk.*}）—— 切块由文档结构决定，这两项不再生效；
 *                        保留字段只为不破坏既有构造点
 * @param chunkOverlap    ★ 同上（已废弃）
 * @param hybridEnabled   是否启用混合检索（关掉则只有向量路）
 * @param keywordChannel  关键词路实现（bigram / off）
 * @param rrfK            RRF 平滑常数（★ 站 22 实测扫描定，不拍脑袋）
 * @param vectorWeight    向量路在 RRF 里的权重
 * @param keywordWeight   关键词路在 RRF 里的权重
 */
@ConfigurationProperties(prefix = "mvp.rag")
public record RagProperties(
        Boolean enabled,
        String baseUrl,
        String model,
        Integer dimensions,
        String table,
        Integer topK,
        // ★ 站 27：每通道的召回预算（漏斗第一段）
        Integer recallBudget,
        Double scoreThreshold,
        Double scoreMargin,
        Integer chunkSize,
        Integer chunkOverlap,
        // ★ 站 22：混合检索（向量路 + 关键词路 + RRF 融合）
        Boolean hybridEnabled,
        String keywordChannel,
        Integer rrfK,
        Double vectorWeight,
        Double keywordWeight,
        // ★ 站 25：关键词路的命中下限（语料变大后 IDF 基线变了 ⇒ 必须重量）
        Double keywordMinScore,
        // ★ 站 25：关键词路至少要命中几个不同的 gram（单 gram 可能是跨词边界的巧合）
        Integer keywordMinGrams,
        // ★ 站 32：单条命中块的【注入上限】（字符）。
        //   检索命中的是【整块正文】，一条块动辄 800~1500 字 ⇒ topK=3 就是 4000+ 字进上下文
        //   ⇒ 模型要写「综述式长答复」⇒ 撞输出上限被截断（实测：答复断在半句话）。
        //   ⇒ 这里给单条块封顶（默认 800，够覆盖「标题 + 政策首句」这段最有用的部分），
        //   截断处标注「已截断」，让模型知道还有全文。
        Integer injectionMaxChars) {

    private static final boolean DEFAULT_ENABLED = true;
    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:11434";
    private static final String DEFAULT_MODEL = "bge-m3:latest";
    private static final int DEFAULT_DIMENSIONS = 1024;
    private static final String DEFAULT_TABLE = "cs_knowledge_vector";
    /** ★ 站 32：单条命中块注入上下文的字符上限（默认）。 */
    private static final int DEFAULT_INJECTION_MAX_CHARS = 800;
    /**
     * 最终进 LLM 的条数（漏斗第三段，ragent 叫 {@code contextTopK}）。
     *
     * <p>★ 站 27：以前一个 {@code topK} 同时当「召回条数」与「最终条数」用
     * ⇒ 模型多要几条，检索就少召几条（<b>要得多反而拿得少</b>）。</p>
     */
    private static final int DEFAULT_TOP_K = 3;
    /**
     * 每通道的召回条数（漏斗第一段，ragent 叫 {@code recallBudget}）。
     *
     * <p>【实测】站 27：这是「要多召回」的那一段 —— 与最终条数<b>解耦</b>，
     * 候选池（第二段）再从中挑，最后裁到 {@code contextTopK}。</p>
     */
    private static final int DEFAULT_RECALL_BUDGET = 10;
    /**
     * 默认相似度阈值。
     *
     * <p>【实测，站 21，24 条语料】相关问法的首位相似度 ≥ 0.67、无关问法 ≤ 0.39；
     * 阈值扫描 0.45/0.55/0.60/0.65 的 Recall@1 <b>完全一样（0.889 = 32/36）</b>，
     * 0.70 起变差、0.75 崩到 0.611 ⇒ 取 0.6。</p>
     *
     * <p>【★ 实测，站 25，51 条语料】0.60 ⇒ 48/55、<b>0.65 ⇒ 48/55（不丢命中）</b>、
     * 0.70 ⇒ 46/55、0.75 ⇒ 36/55 ⇒ 取 <b>0.65</b>：
     * 语料翻倍后同域相似度基线整体抬高，绝对阈值要跟着抬一档。</p>
     *
     * <p>⚠️ 这是<b>本语料</b>上的测量值，换语料要重新量 —— 阈值不是普适常数。
     * （站 19 时语料只有 4 条，阈值是在那上面量的；站 21 扩到 24 条后
     * <b>重新量过并沿用</b>；站 25 扩到 51 条后<b>又量了一次</b>。）</p>
     */
    private static final double DEFAULT_SCORE_THRESHOLD = 0.65;
    /**
     * 默认相对阈值（score margin）：<b>只保留与首名相似度相差在它以内的分块</b>。
     *
     * <p>【实测，站 21，24 条语料】跨政策的相似度基线就有 0.67（同属售后域）⇒
     * 绝对阈值分不开「答案」与「主题相邻」，<b>差值才分得开</b>；
     * 相对阈值 0.0 反而把正确答案砍掉。</p>
     *
     * <p>【实测，站 25，51 条语料】0.05~0.20 的差别只在混合路那一格（49 vs 48）⇒ 取 <b>0.05</b>。</p>
     *
     * <p>⚠️ 这是<b>本语料</b>上的测量值，换语料要重新量 —— 它不是普适常数。</p>
     */
    private static final double DEFAULT_SCORE_MARGIN = 0.05;

    private static final int DEFAULT_CHUNK_SIZE = 300;
    private static final boolean DEFAULT_HYBRID_ENABLED = true;
    private static final String DEFAULT_KEYWORD_CHANNEL = "bigram";
    /**
     * RRF 平滑常数：教科书取 60；本站按候选池量级实测扫描后取 <b>20</b>
     * （理由同 ragent：候选池只有 20~40 条，k=60 会把头尾名次的分数差拉平；
     *   【实测】k 取 10/20/60 在向量权重 ≥3 时结果完全一样）。
     */
    private static final int DEFAULT_RRF_K = 20;
    /**
     * 向量路权重。
     *
     * <p>【实测，站 22 扫描】等权（1:1）时关键词路会<b>帮倒忙</b>：混合 31/36 &lt; 纯向量 32/36；
     * 向量权重 ≥2 时回到 32/36（2 / 3 / 5 三档结果完全一样）。</p>
     *
     * <p>⚠️ <b>「回到 32/36」不等于「变好了」</b>：逐条比对是
     * <b>修好 1 条（q15 退货运费谁出）、退化 1 条（q05 退款能退到别的银行卡吗）</b>
     * ⇒ <b>净 0</b>。混合检索在本语料上<b>没有提升召回</b>，
     * 它的价值在「向量路挂掉时顶上」与「给下一站精排提供更全的候选池」。</p>
     */
    private static final double DEFAULT_VECTOR_WEIGHT = 3.0;
    private static final double DEFAULT_KEYWORD_WEIGHT = 1.0;
    /**
     * 关键词路命中下限（IDF 加权总分）。
     *
     * <p>★ 站 25：语料 24 → 51 条后 IDF 基线变了 ⇒ 这个下限<b>必须重量</b>，
     * 原来的 1.6 会让一条「库里没有」的问句也命中。</p>
     */
    private static final double DEFAULT_KEYWORD_MIN_SCORE = 1.6;
    /**
     * 关键词路至少要命中几个不同的 gram：<b>2</b>。
     *
     * <p>【实测，站 25，51 条语料】单个 gram 的命中不可信 ——
     * 问「宽带续费怎么办」会命中「退款手续费」，靠的是「续费」这个<b>跨词边界</b>的 bigram
     * （手续|续费）⇒ 误召回 1/7；改成 ≥2 个 gram 后误召回 <b>1 → 0</b>，
     * 而混合路的命中数<b>一点没掉</b>（49/55）。</p>
     *
     * <p>★ 这条推翻了站 21 的结论（那时在 24 条语料上量过并否掉了「≥2 个 gram」）——
     * <b>语料一变，结论必须重量</b>。</p>
     */
    private static final int DEFAULT_KEYWORD_MIN_GRAMS = 2;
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

    /** 最终条数（漏斗第三段）。 */
    public int resolvedTopK() {
        return topK == null || topK <= 0 ? DEFAULT_TOP_K : topK;
    }

    /** 每通道的召回预算（漏斗第一段）。 */
    public int resolvedRecallBudget() {
        return recallBudget == null || recallBudget <= 0 ? DEFAULT_RECALL_BUDGET : recallBudget;
    }

    /**
     * ★ 站 27：<b>漏斗单调不变式的启动期校验</b>（照 ragent 的 {@code SearchChannelProperties}）。
     *
     * <p>不变式：{@code recallBudget ≥ contextTopK} 且 {@code candidateLimit ≥ contextTopK}。
     * 违反 ⇒ <b>启动即失败并说明怎么改</b> ——
     * 「召回还没最终条数多」或「送进精排的候选池还没最终条数多」，
     * 这两种配置在运行期表现为「要得多反而拿得少」，很难查。</p>
     *
     * @param candidateLimit 送进精排的候选池上限（第二段）
     */
    public void validateFunnel(int candidateLimit) {
        int contextTopK = resolvedTopK();
        int recall = resolvedRecallBudget();
        // ⚠️ 「最终条数 ≤ 0」这一条不查了：resolvedTopK() 会把它回退成默认值（永远 > 0）
        //   ⇒ 那条分支不可达，写在那里只是装饰（★ 门禁也要「可达」，不可达的检查等于没检查）。
        if (recall < contextTopK) {
            throw new IllegalStateException(
                    "mvp.rag.recall-budget(" + recall + ") 必须 ≥ mvp.rag.top-k(" + contextTopK + ")"
                            + "：召回还没最终条数多 ⇒ 模型多要几条反而拿得更少。请调大 recall-budget。");
        }
        if (candidateLimit < contextTopK) {
            throw new IllegalStateException(
                    "mvp.rag.rerank.candidate-limit(" + candidateLimit + ") 必须 ≥ mvp.rag.top-k(" + contextTopK + ")"
                            + "：送进精排的候选池还没最终条数多 ⇒ 精排无从产出足量结果。请调大 candidate-limit。");
        }
    }

    public double resolvedScoreThreshold() {
        return scoreThreshold == null ? DEFAULT_SCORE_THRESHOLD : scoreThreshold;
    }

    public double resolvedScoreMargin() {
        return scoreMargin == null || scoreMargin < 0 ? DEFAULT_SCORE_MARGIN : scoreMargin;
    }

    public boolean resolvedHybridEnabled() {
        return hybridEnabled == null || hybridEnabled;
    }

    public String resolvedKeywordChannel() {
        return keywordChannel == null || keywordChannel.isBlank() ? DEFAULT_KEYWORD_CHANNEL : keywordChannel;
    }

    public int resolvedRrfK() {
        return rrfK == null || rrfK <= 0 ? DEFAULT_RRF_K : rrfK;
    }

    public double resolvedVectorWeight() {
        return vectorWeight == null ? DEFAULT_VECTOR_WEIGHT : vectorWeight;
    }

    public double resolvedKeywordWeight() {
        return keywordWeight == null ? DEFAULT_KEYWORD_WEIGHT : keywordWeight;
    }

    public double resolvedKeywordMinScore() {
        return keywordMinScore == null || keywordMinScore < 0 ? DEFAULT_KEYWORD_MIN_SCORE : keywordMinScore;
    }

    public int resolvedKeywordMinGrams() {
        return keywordMinGrams == null || keywordMinGrams <= 0 ? DEFAULT_KEYWORD_MIN_GRAMS : keywordMinGrams;
    }

    /**
     * 单条命中块注入上下文的字符上限（★ 站 32）。
     *
     * <p>≤0 表示不限制（保留旧行为）。</p>
     */
    public int resolvedInjectionMaxChars() {
        return injectionMaxChars == null || injectionMaxChars <= 0
                ? DEFAULT_INJECTION_MAX_CHARS : injectionMaxChars;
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
