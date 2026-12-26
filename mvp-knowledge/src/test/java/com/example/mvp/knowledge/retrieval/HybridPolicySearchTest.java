package com.example.mvp.knowledge.retrieval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 22：<b>混合检索</b>的语义用例（离线）。
 *
 * <h3>最要紧的一条</h3>
 * <p><b>「没命中」与「检索不可用」必须分开</b>：
 * 两路都空 ⇒ 工具会说「未检索到…不要凭印象」；
 * 有路挂了且没有别的路能答 ⇒ 工具会说「暂时不可用…稍后再试」。
 * <b>把故障说成「平台没这条政策」是最坏的一种错</b>（模型会照着编）。</p>
 */
class HybridPolicySearchTest {

    private static RagChunk chunk(String docId, String origin) {
        return new RagChunk(docId, "c0", "标题 " + docId, "退款",
                "after-sales-policy.md", "正文 " + docId, 0.8, origin, null);
    }

    /** 可设成命中 / 空 / 抛异常的假通道。 */
    private static PolicySearch route(List<RagChunk> chunks, RuntimeException failure) {
        return (query, topK) -> {
            if (failure != null) {
                throw failure;
            }
            return chunks;
        };
    }

    private static KeywordChannel keyword(List<RagChunk> chunks, RuntimeException failure) {
        return (query, topK) -> {
            if (failure != null) {
                throw failure;
            }
            return chunks;
        };
    }

    @Test
    @DisplayName("站22-08：向量路挂掉但关键词路还能答 ⇒ 照常给结果（不该整条链失败）")
    void keywordPathCoversVectorOutage() {
        HybridPolicySearch search = new HybridPolicySearch(
                route(List.of(), new IllegalStateException("向量库不可用")),
                keyword(List.of(chunk("K1", "关键词")), null),
                3.0, 1.0, 20);

        List<RagChunk> hits = search.search("退货运费谁出", 3);

        assertEquals(1, hits.size(), "关键词路应当顶上，实际: " + hits.size());
        assertEquals("K1", hits.get(0).docId());
    }

    @Test
    @DisplayName("站22-09：两路都挂 ⇒ 抛出去（工具据此说「暂时不可用」，而不是「未检索到」）")
    void bothRoutesDownThrows() {
        HybridPolicySearch search = new HybridPolicySearch(
                route(List.of(), new IllegalStateException("向量库不可用")),
                keyword(List.of(), new IllegalStateException("知识库不可用")),
                3.0, 1.0, 20);

        assertThrows(IllegalStateException.class, () -> search.search("到账", 3),
                "两路都不可用时要抛出去 —— 否则工具会把故障说成「库里没这条政策」");
    }

    @Test
    @DisplayName("站22-10：两路都没命中 ⇒ 空列表（工具据此说「未检索到」）")
    void bothRoutesEmptyReturnsEmpty() {
        HybridPolicySearch search = new HybridPolicySearch(
                route(List.of(), null), keyword(List.of(), null), 3.0, 1.0, 20);

        assertTrue(search.search("今天天气怎么样", 3).isEmpty(),
                "没命中就是空列表 —— 与「检索不可用」是两种不同的结果");
    }

    @Test
    @DisplayName("站22-11：两路都命中时按 RRF 融合排序")
    void bothRoutesHitAreFused() {
        HybridPolicySearch search = new HybridPolicySearch(
                route(List.of(chunk("A", "向量")), null),
                keyword(List.of(chunk("B", "关键词")), null),
                3.0, 1.0, 20);

        List<RagChunk> hits = search.search("到账", 3);

        assertEquals(2, hits.size(), "两路的命中都要在融合结果里，实际: " + hits.size());
        assertEquals("A", hits.get(0).docId(),
                "向量权重 3 倍时向量路的第一条居首，实际: "
                        + hits.stream().map(RagChunk::docId).toList());
    }

    @Test
    @DisplayName("站22-12：只剩关键词路时，它拿的是【关键词权重】而不是向量路的 3 倍权重")
    void keywordRouteKeepsItsOwnWeightWhenVectorRouteIsEmpty() {
        HybridPolicySearch search = new HybridPolicySearch(
                route(List.of(), null),
                keyword(List.of(chunk("K1", "关键词")), null),
                3.0, 1.0, 20);

        List<RagChunk> hits = search.search("退货运费谁出", 3);

        assertEquals(1, hits.size());
        // RRF：权重 / (k + 名次 + 1) = 1.0 / (20 + 0 + 1)
        double expected = 1.0 / 21.0;
        double actual = hits.get(0).fusionScore() == null ? -1 : hits.get(0).fusionScore();
        assertEquals(expected, actual, 1e-9,
                "权重必须跟着【路】走 —— 向量路空时，关键词路若继承了 3 倍权重，融合分会虚高 3 倍");
    }

    @Test
    @DisplayName("站22-13：向量路挂掉时，关键词路同样只拿自己的权重")
    void keywordRouteKeepsItsOwnWeightWhenVectorRouteFails() {
        HybridPolicySearch search = new HybridPolicySearch(
                route(List.of(), new IllegalStateException("向量库不可用")),
                keyword(List.of(chunk("K1", "关键词")), null),
                3.0, 1.0, 20);

        List<RagChunk> hits = search.search("退货运费谁出", 3);

        assertEquals(1, hits.size());
        double actual = hits.get(0).fusionScore() == null ? -1 : hits.get(0).fusionScore();
        assertEquals(1.0 / 21.0, actual, 1e-9,
                "降级到单路时权重同样不能错配");
    }
}
