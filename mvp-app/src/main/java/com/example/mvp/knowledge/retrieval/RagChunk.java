package com.example.mvp.knowledge.retrieval;

/**
 * ★ 站 19/22：<b>一条召回出来的政策片段</b>。
 *
 * <h3>为什么带这么多字段</h3>
 * <p>召回结果要能<b>带来源</b> —— 模型答复时说「依据平台规则（退款到账时间）」，
 * 而不是凭空断言。来源锚点是 {@code docId}（对应 {@code cs_knowledge.doc_id}），
 * 另外还带分类与来源文件，便于按需过滤与展示。</p>
 *
 * <h3>★ 站 22：分数有两套，别混用</h3>
 * <ul>
 *   <li>{@code score} —— <b>向量相似度</b>（cosine）。<b>只有向量路命中的才有</b>；
 *       关键词路命中的是 {@code null}。</li>
 *   <li>{@code fusionScore} —— <b>RRF 融合分</b>（名次型分数：Σ 权重/(k+名次+1)）。
 *       <b>它不是相似度</b>，不可跨问句比较，只用于排序。</li>
 * </ul>
 * ⇒ 所以工具输出里标的是「相似度」（向量路才有）与「命中通道」，**不把 RRF 分当相似度给模型看**。
 *
 * @param docId       文档 id（来源锚点）
 * @param chunkId     分块 id（同一文档内的第几块）
 * @param title       标题
 * @param category    分类（退款 / 退货 / 物流 / 换货 / …）
 * @param source      来源文件
 * @param text        分块正文
 * @param score       向量相似度（关键词路命中时为 null）
 * @param origin      命中通道（"向量" / "关键词" / "向量+关键词"）
 * @param fusionScore RRF 融合分（仅在融合检索里有值）
 */
public record RagChunk(String docId, String chunkId, String title, String category,
                       String source, String text, Double score,
                       String origin, Double fusionScore) {

    /** 兼容旧调用点（只有向量路命中时用）。 */
    public RagChunk(String docId, String chunkId, String title, String category,
                    String source, String text, Double score) {
        this(docId, chunkId, title, category, source, text, score,
                score == null ? null : "向量", null);
    }
}
