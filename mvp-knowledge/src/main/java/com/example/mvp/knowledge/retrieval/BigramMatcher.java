package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.entity.KnowledgePO;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 21：<b>关键词降级路的 2-gram 匹配器</b>（BM25 的简化版：IDF 加权）。
 *
 * <h3>为什么要有它（以及为什么不是「数命中个数」）</h3>
 * <p>站 19 的降级路是「问句切 2-gram，看每条政策命中几个」，
 * 而站 21 的评测集当场抓到它的一个真缺陷：
 * 问「我想申请信用卡额度提升」（<b>库里没有这条</b>）时，
 * 通用词「<b>申请</b>」这一个 2-gram 就命中了 <b>9 条政策</b> ⇒
 * 降级路会把一堆不相干的政策当政策答出去。</p>
 *
 * <p>单纯把门槛提到「命中 ≥ 2」能堵住这个洞，但会砍掉另一类合法命中：
 * 「发票什么时候开」这种问句只命中 1 个 2-gram（「发票」），
 * 而「发票」恰恰是<b>很专有</b>的词。</p>
 *
 * <p>⇒ 正确的做法是 BM25 的核心思想：<b>按词的稀有度加权</b>。
 * 一个出现在 9 条政策里的通用词（「申请」）信息量低，
 * 一个只出现在 2 条政策里的专有词（「发票」）信息量高：</p>
 *
 * <pre>
 *   idf(gram) = ln(1 + N / df(gram))          N = 语料条数，df = 含该 gram 的政策条数
 *   score(policy) = Σ idf(gram)              只累加「该政策命中、且问句里有」的 gram
 * </pre>
 *
 * <p>【实测】同一批问句下：通用词「申请」的 idf ≈ 0.98（低）、
 * 专有词「发票」的 idf ≈ 2.48（高）⇒ 两者不再被同等对待。</p>
 *
 * <h3>★ 这个类是【单一真相】</h3>
 * <p>生产（{@link KnowledgeService} 的降级路）与评测程序（{@code verify/RagEvalRealCheck}）
 * <b>都调它</b> ⇒ 评测量到的就是生产跑的那份逻辑，
 * 不会出现「评测里门槛是 2、生产里是 3，两边还各自以为一致」。</p>
 */
public final class BigramMatcher {

    /**
     * ★ 最低得分（IDF 加权后的总分）。
     *
     * <p>【实测】它在本站 24 条政策的语料上：
     * 把「只有通用词」的无关问句挡在外面，同时保住「专有词命中」的合法兜底。</p>
     */
    public static final double MIN_SCORE = 1.6;

    /**
     * ★ 站 25：命中【至少几个不同的 gram】才算命中。
     *
     * <p>【实测，51 条语料】问「宽带续费怎么办」会命中「退款手续费」——
     * 靠的是「续费」这个<b>跨了词边界</b>的 bigram（手续|续费）⇒
     * <b>单个 gram 的命中不可信</b>。
     * 站 21 在 24 条语料上量过「≥2 个 gram」并否掉了它（那时砍掉 6 条合法命中）——
     * 语料变了，<b>结论必须重量</b>（见站 25 文档的扫描表）。</p>
     */
    public static final int MIN_GRAMS = 1;

    private BigramMatcher() {
    }

    /**
     * 一条命中（政策 + 得分）。
     *
     * @param docId 命中的政策 doc_id
     * @param score IDF 加权后的总分
     */
    public record Hit(String docId, double score) {
    }

    /**
     * 用 2-gram + IDF 加权做近似匹配。
     *
     * @param query    用户问句
     * @param corpus   全部政策（用来算 df 与候选）
     * @param category 分类过滤（可空；非空则只在该分类里找）
     * @param limit    最多返回几条
     * @return 命中的政策（按得分从高到低）
     */
    public static List<KnowledgePO> match(String query, List<KnowledgePO> corpus,
                                           String category, int limit) {
        return match(query, corpus, category, limit, MIN_SCORE);
    }

    /**
     * ★ 站 25：<b>可调下限</b>的匹配。
     *
     * <p>为什么下限要能调：{@link #MIN_SCORE} 是在 24 条语料上量的，
     * 语料扩到 51 条后 IDF 基线变了 ⇒ 同一条问句的得分不一样了
     * ⇒ 「1.6 够不够严」必须<b>重新量</b>，而常量没法量。</p>
     *
     * @param minScore 命中下限（IDF 加权总分）
     */
    public static List<KnowledgePO> match(String query, List<KnowledgePO> corpus,
                                           String category, int limit, double minScore) {
        return match(query, corpus, category, limit, minScore, MIN_GRAMS);
    }

    /** ★ 站 25：可调下限 + 可调命中 gram 个数的匹配。 */
    public static List<KnowledgePO> match(String query, List<KnowledgePO> corpus,
                                           String category, int limit,
                                           double minScore, int minGrams) {
        List<Hit> hits = matchWithScores(query, corpus, category, limit, minScore, minGrams);
        List<KnowledgePO> result = new ArrayList<>(hits.size());
        for (Hit hit : hits) {
            for (KnowledgePO po : corpus) {
                if (po.getDocId().equals(hit.docId())) {
                    result.add(po);
                    break;
                }
            }
        }
        return result;
    }

    /**
     * 与 {@link #match} 相同，但额外返回得分（评测要拿它看「命中得有多勉强」）。
     *
     * @param query    用户问句
     * @param corpus   全部政策
     * @param category 分类过滤（可空）
     * @param limit    最多返回几条
     * @return 命中列表（按得分从高到低）
     */
    public static List<Hit> matchWithScores(String query, List<KnowledgePO> corpus,
                                            String category, int limit) {
        return matchWithScores(query, corpus, category, limit, MIN_SCORE, MIN_GRAMS);
    }

    /** ★ 站 25：可调下限的带分匹配（见 {@link #match(String, List, String, int, double)}）。 */
    public static List<Hit> matchWithScores(String query, List<KnowledgePO> corpus,
                                            String category, int limit, double minScore) {
        return matchWithScores(query, corpus, category, limit, minScore, MIN_GRAMS);
    }

    /**
     * ★ 站 25：<b>可调下限 + 可调命中 gram 个数</b>的带分匹配。
     *
     * @param minGrams 至少要命中几个不同的 gram（1 = 只要有一个就算命中）
     */
    public static List<Hit> matchWithScores(String query, List<KnowledgePO> corpus,
                                            String category, int limit,
                                            double minScore, int minGrams) {
        if (query == null || corpus == null || corpus.isEmpty()) {
            return List.of();
        }
        Set<String> grams = bigrams(query);
        if (grams.isEmpty()) {
            return List.of();
        }
        // ① 每个 gram 的文档频率（出现在多少条政策里）⇒ IDF
        int total = corpus.size();
        Map<String, Integer> df = new LinkedHashMap<>();
        for (String gram : grams) {
            int count = 0;
            for (KnowledgePO po : corpus) {
                if (haystack(po).contains(gram)) {
                    count++;
                }
            }
            df.put(gram, count);
        }
        // ② 每条政策的加权得分
        Map<String, Double> scores = new LinkedHashMap<>();
        for (KnowledgePO po : corpus) {
            if (category != null && !category.isEmpty() && !category.equals(po.getCategory())) {
                continue;
            }
            String text = haystack(po);
            double score = 0;
            int matched = 0;
            for (String gram : grams) {
                if (text.contains(gram)) {
                    score += idf(total, df.get(gram));
                    matched++;
                }
            }
            // ★ 站 25：命中【gram 个数】也要够 —— 一个 bigram 可能是跨词边界的巧合。
            //   【实测】问「宽带续费怎么办」命中「退款手续费」，靠的就是
            //   「续费」这个跨了词边界的 bigram（手续|续费）⇒ 单个 gram 的命中不可信。
            if (score >= minScore && matched >= minGrams) {
                scores.put(po.getDocId(), score);
            }
        }
        List<Hit> hits = new ArrayList<>(scores.size());
        scores.forEach((docId, score) -> hits.add(new Hit(docId, score)));
        hits.sort((a, b) -> Double.compare(b.score(), a.score()));
        return hits.size() > limit ? hits.subList(0, limit) : hits;
    }

    /** 平滑的 IDF：出现得越少 ⇒ 权重越高。 */
    static double idf(int total, int df) {
        if (df <= 0) {
            return 0;
        }
        return Math.log(1.0 + (double) total / (double) df);
    }

    /** 政策参与匹配的可检索文本：标题 + 正文。 */
    private static String haystack(KnowledgePO po) {
        return (po.getTitle() == null ? "" : po.getTitle())
                + (po.getContent() == null ? "" : po.getContent());
    }

    /**
     * 问句的不重复 2-gram（中文没有词边界 ⇒ 用字面 bigram）。
     *
     * <p>★ <b>站 32 阶段三起改为 public</b>：长期记忆的相关性召回也用它切 gram
     * ⇒ <b>字面切分只有一处实现</b>，不另写一套（否则两边对「什么算一个词」的判断会漂移）。</p>
     */
    public static Set<String> bigrams(String text) {
        String normalized = text.replaceAll("[\\s，。？！、,.?!]", "");
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= normalized.length(); i++) {
            grams.add(normalized.substring(i, i + 2));
        }
        return grams;
    }
}
