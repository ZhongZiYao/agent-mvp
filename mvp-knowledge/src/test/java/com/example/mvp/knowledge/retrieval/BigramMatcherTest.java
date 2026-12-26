package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.entity.KnowledgePO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 21：<b>降级路匹配器</b>（2-gram + IDF 加权）的用例（离线）。
 *
 * <h3>为什么要有这一组</h3>
 * <p>站 21 的评测集当场抓到降级路的一个真缺陷：问「我想申请信用卡额度提升」
 * （<b>库里没有这条</b>）时，通用词「申请」一个 2-gram 就命中了 9 条政策
 * ⇒ 工具会把一堆不相干的政策当政策答出去。</p>
 *
 * <p>⇒ 修法不是「命中个数 ≥ 2」（那样会砍掉 6 条合法兜底命中），而是
 * <b>按词的稀有度加权</b>（BM25 的核心思想）。</p>
 *
 * <p>【实测，同一批 36 条有答案用例 + 4 条无答案用例】
 * <table border="1">
 *   <caption>门槛方案对比</caption>
 *   <tr><th>门槛</th><th>有答案命中</th><th>无答案误召回</th></tr>
 *   <tr><td>命中个数 ≥ 1</td><td>28/36（77.8%）</td><td><b>1 条</b>（申请硬凑）</td></tr>
 *   <tr><td>命中个数 ≥ 2</td><td>22/36（61.1%）</td><td>0 条</td></tr>
 *   <tr><td><b>IDF 加权 ≥ 1.6</b></td><td><b>28/36（77.8%）</b></td><td><b>0 条</b></td></tr>
 * </table>
 * ⇒ IDF 加权在<b>不牺牲合法命中</b>的前提下把误召回压到 0。</p>
 */
class BigramMatcherTest {

    private static KnowledgePO policy(String docId, String title, String content, String category) {
        KnowledgePO po = new KnowledgePO();
        po.setDocId(docId);
        po.setTitle(title);
        po.setContent(content);
        po.setCategory(category);
        return po;
    }

    /** 语料：4 条政策，其中 3 条都含通用词「申请」⇒ 「申请」的 df=3（低 IDF）。 */
    private static final List<KnowledgePO> CORPUS = List.of(
            policy("kb-refund-partial", "部分退款规则",
                    "订单实付金额的 50% 以内可申请部分退款，审核通过后 24 小时内原路退回。", "退款"),
            policy("kb-logistics-insurance", "运费险规则",
                    "订单包含运费险时，退货运费由平台承担。已投保但未使用的运费险可申请退款。", "物流"),
            policy("kb-return-window", "无理由退货时限",
                    "商品签收后 7 天内且不影响二次销售，可申请无理由退货。", "退货"),
            policy("kb-invoice-timing", "发票开具时间",
                    "电子发票在订单完成后 24 小时内开具。抬头开错的可在「我的订单」里作废重开。", "发票"));

    @Test
    @DisplayName("站21-21：通用词硬凑 —— 问句里的「申请」不该命中一堆不相干的政策")
    void genericWordDoesNotMatch() {
        List<BigramMatcher.Hit> hits =
                BigramMatcher.matchWithScores("我想申请信用卡额度提升", CORPUS, null, 5);

        assertTrue(hits.isEmpty(),
                "通用词「申请」不该让降级路命中不相干的政策，实际: " + hits);
    }

    /**
     * ★ 站 25：<b>「命中几个 gram」要能调</b>，因为单 gram 命中可能是跨词边界的巧合。
     *
     * <p>【实测，51 条语料】问「宽带续费怎么办」命中「退款手续费」——
     * 靠的是「续费」这个 bigram，它在「手续费」里<b>跨了词边界</b>（手续|续费）。
     * ⇒ 关键词路改成「至少命中 2 个不同的 gram」后误召回 1 → 0。</p>
     */
    @Test
    @DisplayName("站25-01：只命中 1 个跨词边界的 gram ⇒ ≥2 gram 模式下不算命中")
    void singleCrossWordBoundaryGramIsRejected() {
        // ⚠️ 语料至少要 5 条：IDF 分母太小的话（idf(1,1)=0.69）根本过不了 1.6 的下限
        List<KnowledgePO> corpus = new ArrayList<>(CORPUS);
        corpus.add(policy("kb-refund-fee", "退款手续费",
                "使用第三方支付渠道的部分退款，单笔手续费不超过 1 元，由渠道在退款时直接扣除。", "退款"));

        // 「宽带续费怎么办」与「手续费」的公共 bigram 只有「续费」（手续|续费 跨了词边界）
        List<BigramMatcher.Hit> oneGram =
                BigramMatcher.matchWithScores("宽带续费怎么办", corpus, null, 5, 1.6, 1);
        List<BigramMatcher.Hit> twoGrams =
                BigramMatcher.matchWithScores("宽带续费怎么办", corpus, null, 5, 1.6, 2);

        assertFalse(oneGram.isEmpty(), "单 gram 模式下它会命中（这正是误召回的来源），实际: " + oneGram);
        assertTrue(twoGrams.isEmpty(),
                "≥2 个 gram 时不该命中（跨词边界的单个 bigram 不可信），实际: " + twoGrams);
    }

    /**
     * ★ 站 25：<b>把「≥2 个 gram」的代价钉下来</b> —— 它<b>不是</b>免费的改进。
     *
     * <p>「发票什么时候开」只命中一个 gram（「发票」）⇒ ≥2 gram 模式下关键词路会把它放掉。
     * 【实测，51 条语料】关键词路的命中数因此从 39/55 掉到 34/55；
     * 而<b>混合路的命中数一点没掉</b>（49/55）—— 因为向量路把这类用例接住了。
     * ⇒ 这就是「关键词路只是补位、不是主路」的又一条证据，也是这条规则的真实代价。</p>
     */
    @Test
    @DisplayName("站25-02：≥2 gram 会放过「只命中一个专有词」的合法命中（代价要写清楚）")
    void twoGramModeSacrificesSingleWordHits() {
        List<BigramMatcher.Hit> oneGram =
                BigramMatcher.matchWithScores("发票什么时候开", CORPUS, null, 5, 1.6, 1);
        List<BigramMatcher.Hit> twoGrams =
                BigramMatcher.matchWithScores("发票什么时候开", CORPUS, null, 5, 1.6, 2);

        assertFalse(oneGram.isEmpty(), "单 gram 模式下应当命中「发票」这条，实际: " + oneGram);
        assertEquals("kb-invoice-timing", oneGram.get(0).docId(), "命中的应当是发票那条");
        assertTrue(twoGrams.isEmpty(),
                "≥2 gram 模式下它会被放掉 —— 这是这条规则的代价（实测：关键词路 39→34，"
                        + "而混合路由向量路兜住，命中数没变），实际: " + twoGrams);
    }

    @Test
    @DisplayName("站21-22：专有词要能命中 —— 「发票」只有一个 2-gram 也算数")
    void specificWordMatches() {
        List<BigramMatcher.Hit> hits =
                BigramMatcher.matchWithScores("发票什么时候开", CORPUS, null, 5);

        assertFalse(hits.isEmpty(), "「发票」是专有词，应当命中，实际: " + hits);
        assertEquals("kb-invoice-timing", hits.get(0).docId(),
                "命中的应当是发票那条，实际: " + hits);
    }

    @Test
    @DisplayName("站21-23：IDF —— 出现得越普遍的词，权重越低")
    void commonWordsCarryLessWeight() {
        // 「申请」出现在 3 条政策里 ⇒ df=3；「发票」只在 1 条里 ⇒ df=1
        double common = BigramMatcher.idf(CORPUS.size(), 3);
        double specific = BigramMatcher.idf(CORPUS.size(), 1);

        assertTrue(specific > common,
                "专有词的 IDF 必须高于通用词，实际: 通用 " + common + " 专有 " + specific);
    }

    @Test
    @DisplayName("站21-24：分类过滤仍然生效")
    void categoryFilterStillApplies() {
        List<BigramMatcher.Hit> hits =
                BigramMatcher.matchWithScores("退货运费谁出", CORPUS, "物流", 5);

        assertFalse(hits.isEmpty(), "应当命中运费险那条，实际: " + hits);
        for (BigramMatcher.Hit hit : hits) {
            assertEquals("物流", CORPUS.stream()
                    .filter(p -> p.getDocId().equals(hit.docId()))
                    .findFirst().orElseThrow().getCategory(),
                    "命中项必须都在指定分类里，实际: " + hit);
        }
    }
}
