package com.example.mvp.agent.tool;

import com.example.mvp.agent.tool.KnowledgeTools;
import com.example.mvp.knowledge.retrieval.PolicySearch;
import com.example.mvp.knowledge.retrieval.RagChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 19/22：<b>政策工具的检索契约</b>的用例（离线）。
 *
 * <h3>★ 站 22 的语义变化</h3>
 * <p>站 19 时关键词路是<b>降级兜底</b>（只有向量服务不可用时才走，输出会标
 * 「已退回关键词直查」）。站 22 起它是<b>常驻的一路</b>（混合检索的一部分）
 * ⇒ 工具的契约变成：
 * <ul>
 *   <li>检索层返回什么就按什么输出，<b>带来源、带命中通道</b>；</li>
 *   <li><b>「没命中」与「检索不可用」必须分开</b>：前者说「未检索到…不要凭印象」，
 *       后者说「暂时不可用…稍后再试」—— <b>把故障说成「平台没这条政策」是最坏的一种错</b>。</li>
 * </ul>
 */
class PolicyToolsRagTest {

    /** 假检索端口：可设成命中 / 空 / 抛异常。 */
    private static final class FakeSearch implements PolicySearch {

        private final List<RagChunk> chunks;
        private final RuntimeException failure;

        FakeSearch(List<RagChunk> chunks) {
            this.chunks = chunks;
            this.failure = null;
        }

        FakeSearch(RuntimeException failure) {
            this.chunks = List.of();
            this.failure = failure;
        }

        @Override
        public List<RagChunk> search(String query, int topK) {
            if (failure != null) {
                throw failure;
            }
            return chunks;
        }
    }

    private static RagChunk vectorHit() {
        return new RagChunk("kb-refund-arrival", "c0", "退款到账时间", "退款",
                "after-sales-policy.md", "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。",
                0.82, "向量", 0.0161);
    }

    private static RagChunk keywordHit() {
        // ★ 关键词路命中：<b>没有向量相似度</b>（score 必须是 null）
        return new RagChunk("kb-invoice-timing", "c0", "发票开具时间", "发票",
                "billing-policy.md", "电子发票在订单完成后 24 小时内开具。",
                null, "关键词", 0.0081);
    }

    @Test
    @DisplayName("站19-01：命中要带来源（模型才能说「依据平台规则」）")
    void hitCarriesSource() {
        KnowledgeTools tools = new KnowledgeTools(new FakeSearch(List.of(vectorHit())));

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("退款到账时间"), "实际: " + out);
        assertTrue(out.contains("after-sales-policy.md"), "必须带来源文件，实际: " + out);
    }

    @Test
    @DisplayName("站19-02：两路都没命中 —— 明确说「未检索到」，不许模型凭印象答规则")
    void missIsHonest() {
        KnowledgeTools tools = new KnowledgeTools(new FakeSearch(List.of()));

        String out = tools.searchPolicy("七天", null, null);

        assertTrue(out.contains("未检索到"), "实际: " + out);
        assertTrue(out.contains("不要凭印象"), "规则类问题最忌讳编造，必须显式禁止，实际: " + out);
    }

    @Test
    @DisplayName("站22-01：检索不可用 ≠ 没有这条政策 —— 要说「暂时不可用」，不是「未检索到」")
    void unavailableIsNotTheSameAsMiss() {
        KnowledgeTools tools = new KnowledgeTools(
                new FakeSearch(new IllegalStateException("向量库不可用：连接被拒")));

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("暂时不可用"), "检索故障要说「暂时不可用」，实际: " + out);
        assertFalse(out.contains("未检索到"),
                "不能把故障说成「库里没这条」—— 那是把故障说成事实，实际: " + out);
    }

    @Test
    @DisplayName("站22-02：query 与 category 同时为空要拒绝（那不叫检索）")
    void requiresQueryOrCategory() {
        KnowledgeTools tools = new KnowledgeTools(new FakeSearch(List.of(vectorHit())));

        String out = tools.searchPolicy(null, null, null);

        assertTrue(out.contains("至少要提供一个"), "实际: " + out);
    }

    @Test
    @DisplayName("站22-03：向量命中的条目带相似度；关键词命中的【没有】相似度（不能拿别的分冒充）")
    void scoresAreLabeledTruthfully() {
        KnowledgeTools tools = new KnowledgeTools(new FakeSearch(List.of(vectorHit(), keywordHit())));

        String out = tools.searchPolicy("到账", null, null);

        assertTrue(out.contains("相似度 0.82"), "向量命中那条要给相似度，实际: " + out);
        assertTrue(out.contains("命中：关键词"), "要标出命中通道，实际: " + out);
        assertTrue(out.contains("命中：向量"), "要标出命中通道，实际: " + out);
        assertFalse(out.contains("0.0161"), "RRF 融合分是名次型分数，不可当相似度给模型看，实际: " + out);
    }
}
