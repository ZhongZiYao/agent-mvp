package com.example.mvp.knowledge.management;

import com.example.mvp.knowledge.entity.KnowledgePO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 19：<b>关键词降级路的近似匹配</b>的用例（离线）。
 *
 * <h3>为什么要有它</h3>
 * <p>站 19 把工具参数改成了「用户的原问题或完整短语」（整句问法的语义区分度好得多），
 * 而关键词路的实现是 {@code LIKE '%关键词%'} ⇒
 * <b>中文整句永远匹配不上</b>（政策正文里不会出现「退款的钱多久能到账」这一整句）
 * ⇒ 向量服务不可用时降级过去，就会「政策明明在，却说未检索到」。</p>
 *
 * <p>⇒ 降级路在<b>语料侧</b>打分：把问句切成 2-gram，看每条政策命中几个。</p>
 */
class KnowledgeServiceBigramTest {

    private static KnowledgePO policy(String docId, String title, String content, String category) {
        KnowledgePO po = new KnowledgePO();
        po.setDocId(docId);
        po.setTitle(title);
        po.setContent(content);
        po.setSource("after-sales-policy.md");
        po.setCategory(category);
        return po;
    }

    /** 关键词路：LIKE 查不到（整句问法），但语料侧有数据。 */
    private static KnowledgeService service(List<KnowledgePO> corpus, List<KnowledgePO> likeHits) {
        return new KnowledgeService(new KnowledgeService.KnowledgeQuery() {
            @Override
            public List<KnowledgePO> search(String keyword, String category, int limit) {
                return likeHits;
            }

            @Override
            public List<KnowledgePO> list() {
                return corpus;
            }
        });
    }

    private static final List<KnowledgePO> CORPUS = List.of(
            policy("kb-refund-arrival", "退款到账时间",
                    "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", "退款"),
            policy("kb-return-window", "退货时限",
                    "商品签收后 7 天内且不影响二次销售，可申请无理由退货。", "退货"),
            policy("kb-exchange", "换货条件",
                    "商品存在质量问题的，签收后 15 天内可申请换货。", "换货"));

    @Test
    @DisplayName("站19-16：整句问法匹配不上时，降级路按 2-gram 重合度补召")
    void fullSentenceFallsBackToBigramMatch() {
        // LIKE 查不到（整句问法）⇒ 走近似匹配
        KnowledgeService service = service(CORPUS, List.of());

        List<KnowledgePO> hits = service.searchPolicy("退款的钱多久能到账", null, 3);

        assertEquals(1, hits.size(), "应当补召出退款那一条，实际: " + hits.size());
        assertEquals("kb-refund-arrival", hits.get(0).getDocId(),
                "补召的应当是命中 2-gram 最多的那条，实际: " + hits.get(0).getDocId());
    }

    @Test
    @DisplayName("站19-17：分类过滤在近似匹配里也生效")
    void bigramMatchRespectsCategory() {
        KnowledgeService service = service(CORPUS, List.of());

        List<KnowledgePO> hits = service.searchPolicy("商品签收后能退吗", "退货", 3);

        assertEquals(1, hits.size(), "应当只在该分类里找，实际: " + hits.size());
        assertEquals("kb-return-window", hits.get(0).getDocId());
    }

    @Test
    @DisplayName("站19-18：问句与语料毫无关系时，不许硬凑一条出来")
    void unrelatedQueryReturnsNothing() {
        KnowledgeService service = service(CORPUS, List.of());

        List<KnowledgePO> hits = service.searchPolicy("今天天气怎么样", null, 3);

        assertTrue(hits.isEmpty(), "毫无关系就该是空 —— 硬凑一条等于编政策，实际: " + hits);
    }

    @Test
    @DisplayName("站21-20：只命中一个通用 2-gram 时不许硬凑 —— 降级路会拿一堆不相干的政策当答案")
    void singleGenericGramIsNotEnough() {
        // 【实测踩到的坑】问「我想申请信用卡额度提升」（库里没有这条）：
        // 通用词「申请」这一个 2-gram 就命中了 9 条政策 ⇒ 门槛是 1 时，
        // 工具会把这些不相干的政策当政策答出去 ⇒ 「未检索到」那条路在降级时是破的。
        KnowledgePO refund = policy("kb-refund-partial", "部分退款规则",
                "订单实付金额的 50% 以内可申请部分退款。", "退款");
        KnowledgeService service = service(List.of(refund), List.of());

        List<KnowledgePO> hits = service.searchPolicy("我想申请信用卡额度提升", null, 3);

        assertTrue(hits.isEmpty(),
                "只靠「申请」一个 2-gram 命中不算数 —— 通用词到处都是，实际召回了: " + hits);
    }

    @Test
    @DisplayName("站19-19：LIKE 命中时优先用 LIKE 的结果（不绕近似匹配）")
    void likeHitWinsOverApproximation() {
        KnowledgePO hit = policy("kb-refund-arrival", "退款到账时间", "退款 3 个工作日", "退款");
        KnowledgeService service = service(CORPUS, List.of(hit));

        List<KnowledgePO> hits = service.searchPolicy("到账", null, 3);

        assertEquals(1, hits.size());
        assertEquals("kb-refund-arrival", hits.get(0).getDocId());
    }
}
