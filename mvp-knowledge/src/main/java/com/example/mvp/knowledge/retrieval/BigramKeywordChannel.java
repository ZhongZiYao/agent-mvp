package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.retrieval.BigramMatcher;
import com.example.mvp.knowledge.management.KnowledgeService;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 22：<b>关键词路的生产实现</b> —— 应用侧的 IDF 加权 2-gram 匹配。
 *
 * <p>复用 {@link BigramMatcher}（站 21 抽出来的那份「单一真相」：
 * 生产降级路与评测程序调的是同一段代码），
 * 这里只是把它<b>从「降级兜底」升格成「混合检索的一路」</b>。</p>
 *
 * <p><b>⚠️ 语义变化（重要）</b>：站 19~21 里关键词路是<b>降级兜底</b>
 * （只有向量服务不可用时才走）；站 22 起它是<b>常驻的一路</b> ——
 * 所以工具输出里不再说「已退回关键词直查」，
 * 而是标明这条是「关键词命中」（关键词路<b>没有</b>向量相似度）。
 * 降级语义只保留在「整条检索链都不可用」时。</p>
 */
public class BigramKeywordChannel implements KeywordChannel {

    private final KnowledgeService knowledgeService;
    /** 直接给语料（评测程序用：它从 JDBC 读语料，不必连 Mapper）。 */
    private final List<KnowledgePO> corpus;
    /**
     * ★ 站 25：命中下限（IDF 加权总分）。
     *
     * <p>【实测】语料从 24 条扩到 51 条后，IDF 基线变了 ⇒ 原来 1.6 的下限
     * 会让一条「库里没有」的问句也命中（误召回 1/4）⇒ 下限必须能调、能重量。</p>
     */
    private final double minScore;
    /** ★ 站 25：至少命中几个不同的 gram（1 = 单个 gram 就算命中）。 */
    private final int minGrams;
    /** ★ 站 27：每通道的召回预算（漏斗第一段）。 */
    private final int recallBudget;

    public BigramKeywordChannel(KnowledgeService knowledgeService) {
        this(knowledgeService, BigramMatcher.MIN_SCORE, BigramMatcher.MIN_GRAMS);
    }

    public BigramKeywordChannel(KnowledgeService knowledgeService, double minScore, int minGrams) {
        this(knowledgeService, minScore, minGrams, 0);
    }

    public BigramKeywordChannel(KnowledgeService knowledgeService, double minScore, int minGrams,
                                 int recallBudget) {
        this.knowledgeService = knowledgeService;
        this.corpus = null;
        this.minScore = minScore;
        this.minGrams = minGrams;
        this.recallBudget = recallBudget;
    }

    public BigramKeywordChannel(List<KnowledgePO> corpus) {
        this(corpus, BigramMatcher.MIN_SCORE, BigramMatcher.MIN_GRAMS);
    }

    public BigramKeywordChannel(List<KnowledgePO> corpus, double minScore, int minGrams) {
        this(corpus, minScore, minGrams, 0);
    }

    public BigramKeywordChannel(List<KnowledgePO> corpus, double minScore, int minGrams,
                                 int recallBudget) {
        this.knowledgeService = null;
        this.corpus = corpus;
        this.minScore = minScore;
        this.minGrams = minGrams;
        this.recallBudget = recallBudget;
    }

    @Override
    public List<RagChunk> search(String query, int topK) {
        List<KnowledgePO> all = corpus != null ? corpus
                : (knowledgeService == null ? null : knowledgeService.listAll());
        if (all == null) {
            throw new IllegalStateException("知识库未配置");
        }
        if (all.isEmpty()) {
            return List.of();
        }
        // ★ 站 27（漏斗第一段）：召回按 recallBudget，返回按调用方的 topK
        //   （与向量路同一口径：先多召回，再按调用方要的数量裁）
        int recall = Math.max(topK, recallBudget);
        List<KnowledgePO> hits = BigramMatcher.match(query, all, null, recall, minScore, minGrams);
        if (hits.size() > topK) {
            hits = hits.subList(0, topK);
        }
        List<RagChunk> chunks = new ArrayList<>(hits.size());
        for (KnowledgePO hit : hits) {
            chunks.add(new RagChunk(hit.getDocId(), "c0", hit.getTitle(), hit.getCategory(),
                    hit.getSource(), hit.getContent(),
                    // ★ 关键词路没有向量相似度 ⇒ score 必须是 null（不能拿 IDF 分冒充相似度）
                    null, "关键词", null));
        }
        return chunks;
    }
}
