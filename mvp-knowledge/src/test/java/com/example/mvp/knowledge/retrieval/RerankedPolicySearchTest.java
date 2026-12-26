package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.retrieval.rerank.NoopRerankClient;
import com.example.mvp.knowledge.retrieval.rerank.RerankClient;
import com.example.mvp.knowledge.retrieval.rerank.RerankedChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 23：<b>精排 + 证据闸门</b>的语义用例（离线）。
 *
 * <h3>三条语义边界</h3>
 * <ol>
 *   <li>精排不可用 ⇒ <b>保持原顺序</b>（不是空、不是异常）；</li>
 *   <li>闸门按<b>整批最高分</b>判定，不合格<b>整批丢弃</b>；</li>
 *   <li>没有分可读 ⇒ <b>放行</b>（照拦等于在精排最不稳时关掉整条知识库侧）。</li>
 * </ol>
 */
class RerankedPolicySearchTest {

    private static RagChunk chunk(String docId) {
        return new RagChunk(docId, "c0", "标题 " + docId, "退款",
                "after-sales-policy.md", "正文 " + docId, 0.8, "向量", null);
    }

    /** 记录被交给底层的 topK（用来验漏斗不变式）。 */
    private static final class RecordingBase implements PolicySearch {
        private final List<RagChunk> chunks;
        private final AtomicInteger lastTopK = new AtomicInteger();

        private RecordingBase(List<RagChunk> chunks) {
            this.chunks = chunks;
        }

        @Override
        public List<RagChunk> search(String query, int topK) {
            lastTopK.set(topK);
            return chunks;
        }
    }

    /** 把指定编号排到最前的假精排器；返回 null 表示「精排不可用」。 */
    private static final class FakeReranker implements RerankClient {
        private final String firstDocId;
        private final boolean unavailable;

        private FakeReranker(String firstDocId, boolean unavailable) {
            this.firstDocId = firstDocId;
            this.unavailable = unavailable;
        }

        @Override
        public List<RerankedChunk> rerank(String query, List<RagChunk> candidates, int topN) {
            if (unavailable) {
                return null;
            }
            List<RerankedChunk> out = new ArrayList<>();
            for (RagChunk chunk : candidates) {
                if (chunk.docId().equals(firstDocId)) {
                    out.add(RerankedChunk.relevant(chunk));
                } else {
                    out.add(RerankedChunk.irrelevant(chunk));
                }
            }
            return out;
        }

        @Override
        public String provider() {
            return "fake";
        }
    }

    @Test
    @DisplayName("站23-10：精排把「相关的那条」提到第一 ⇒ 输出顺序跟着变")
    void rerankerReordersCandidates() {
        RerankedPolicySearch search = new RerankedPolicySearch(
                new RecordingBase(List.of(chunk("A"), chunk("B"), chunk("C"))),
                new FakeReranker("C", false), 8, 0.0);

        List<RagChunk> hits = search.search("退货运费谁出", 3);

        assertEquals(3, hits.size());
        assertEquals("C", hits.get(0).docId(), "精排判定的相关条目应当排第一");
    }

    @Test
    @DisplayName("站23-11：精排不可用 ⇒ 保持召回顺序（降级，不是断链）")
    void unavailableRerankKeepsOriginalOrder() {
        RerankedPolicySearch search = new RerankedPolicySearch(
                new RecordingBase(List.of(chunk("A"), chunk("B"), chunk("C"))),
                new FakeReranker(null, true), 8, 0.0);

        List<RagChunk> hits = search.search("退货运费谁出", 3);

        assertEquals(3, hits.size());
        assertEquals("A", hits.get(0).docId(), "精排不可用时必须保持召回顺序");
        assertEquals("B", hits.get(1).docId());
    }

    @Test
    @DisplayName("站23-12：闸门开着且【没有一条被判为相关】⇒ 整批丢弃（工具据此说「未检索到」）")
    void evidenceGateDropsWholeBatch() {
        // 假精排器把第一条判为相关，但闸门下限高于它的分（1.0）——用「全不相关」构造
        RerankClient allIrrelevant = (query, candidates, topN) -> {
            List<RerankedChunk> out = new ArrayList<>();
            for (RagChunk chunk : candidates) {
                out.add(RerankedChunk.irrelevant(chunk));
            }
            return out;
        };
        RerankedPolicySearch search = new RerankedPolicySearch(
                new RecordingBase(List.of(chunk("A"), chunk("B"))), allIrrelevant, 8, 0.5);

        assertTrue(search.search("今天天气怎么样", 3).isEmpty(),
                "整批都没有真答案 ⇒ 必须整批丢弃（否则「未检索到」会被噪声顶掉）");
    }

    @Test
    @DisplayName("站23-13：闸门开着且有一条被判为相关 ⇒ 放行")
    void evidenceGatePassesWhenSomethingIsRelevant() {
        RerankedPolicySearch search = new RerankedPolicySearch(
                new RecordingBase(List.of(chunk("A"), chunk("B"))),
                new FakeReranker("B", false), 8, 0.5);

        List<RagChunk> hits = search.search("换货有时间限制吗", 3);

        assertEquals(2, hits.size());
        assertEquals("B", hits.get(0).docId());
    }

    @Test
    @DisplayName("站23-14：闸门下限为 0 ⇒ 闸门关闭（默认关：它一开就改变「未检索到」的语义）")
    void gateDisabledByDefault() {
        RerankClient allIrrelevant = (query, candidates, topN) -> {
            List<RerankedChunk> out = new ArrayList<>();
            for (RagChunk chunk : candidates) {
                out.add(RerankedChunk.irrelevant(chunk));
            }
            return out;
        };
        RerankedPolicySearch search = new RerankedPolicySearch(
                new RecordingBase(List.of(chunk("A"), chunk("B"))), allIrrelevant, 8, 0.0);

        assertEquals(2, search.search("今天天气怎么样", 3).size(),
                "闸门关着时不该拦（它只管批级去留，过线后弱证据一并保留）");
    }

    @Test
    @DisplayName("站23-15：漏斗不变式 —— 送进精排的候选池不得小于最终条数")
    void candidatePoolIsNotSmallerThanTopK() {
        RecordingBase base = new RecordingBase(List.of(chunk("A"), chunk("B")));
        RerankedPolicySearch search = new RerankedPolicySearch(base, new NoopRerankClient(), 8, 0.0);

        search.search("到账", 3);

        assertTrue(base.lastTopK.get() >= 8,
                "底层必须按候选池大小召回，实际 topK=" + base.lastTopK.get());
    }

    @Test
    @DisplayName("站23-16：最终条数受 topK 约束（不多给）")
    void resultIsTruncatedToTopK() {
        RerankedPolicySearch search = new RerankedPolicySearch(
                new RecordingBase(List.of(chunk("A"), chunk("B"), chunk("C"), chunk("D"))),
                new FakeReranker("D", false), 8, 0.0);

        assertEquals(2, search.search("到账", 2).size(), "最终条数不得超过 topK");
    }
}
