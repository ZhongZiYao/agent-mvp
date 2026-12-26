package com.example.mvp.knowledge.retrieval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 22：<b>RRF 融合</b>的用例（离线）。
 *
 * <h3>为什么要有它</h3>
 * <p>RRF 的公式本身很简单，但它的<b>两个性质</b>决定了它能不能用：</p>
 * <ol>
 *   <li><b>只用名次</b> ⇒ 两路分数量纲不同也能合（向量是 cosine 0~1，
 *       关键词是 IDF 加权得分，没有上界）；</li>
 *   <li><b>两路都命中的那条会加分</b> ⇒ 这正是混合检索的核心收益
 *       （参考实现那边也是这么描述 RRF 的价值）。</li>
 * </ol>
 */
class RrfFusionTest {

    private static RagChunk chunk(String docId, Double score, String origin) {
        return new RagChunk(docId, "c0", "标题 " + docId, "退款",
                "after-sales-policy.md", "正文 " + docId, score, origin, null);
    }

    @Test
    @DisplayName("站22-04：两路都命中的那条排第一 —— 这是混合检索的核心收益")
    void docHitByBothChannelsWins() {
        List<RagChunk> vector = List.of(chunk("A", 0.80, "向量"), chunk("B", 0.70, "向量"));
        List<RagChunk> keyword = List.of(chunk("B", null, "关键词"), chunk("C", null, "关键词"));

        List<RagChunk> fused = RrfFusion.fuse(List.of(vector, keyword), new double[]{1, 1}, 60, 3);

        assertEquals("B", fused.get(0).docId(),
                "两路都命中的那条应当排第一，实际: " + fused.stream().map(RagChunk::docId).toList());
        assertTrue(fused.get(0).fusionScore() != null, "融合分要写回结果");
        assertEquals("向量+关键词", fused.get(0).origin(),
                "命中通道要标成两路都命中，实际: " + fused.get(0).origin());
    }

    @Test
    @DisplayName("站22-05：单路时融合保持原顺序（不把顺序搞乱）")
    void singleChannelKeepsOrder() {
        List<RagChunk> vector = List.of(chunk("A", 0.80, "向量"), chunk("B", 0.70, "向量"));

        List<RagChunk> fused = RrfFusion.fuse(List.of(vector), new double[]{1, 1}, 60, 3);

        assertEquals(List.of("A", "B"), fused.stream().map(RagChunk::docId).toList());
    }

    @Test
    @DisplayName("站22-06：向量权重更大时，向量路的第一条不被关键词路顶掉")
    void weightDecidesWhoWins() {
        List<RagChunk> vector = List.of(chunk("A", 0.80, "向量"));
        List<RagChunk> keyword = List.of(chunk("B", null, "关键词"));

        List<RagChunk> balanced = RrfFusion.fuse(List.of(vector, keyword), new double[]{1, 1}, 60, 3);
        List<RagChunk> vectorHeavy = RrfFusion.fuse(List.of(vector, keyword), new double[]{3, 1}, 60, 3);

        assertEquals("A", balanced.get(0).docId(),
                "等权时两路的第一条同分 ⇒ 按插入顺序（向量在前）⇒ 向量的 A 应当在前。实际: "
                        + balanced.stream().map(RagChunk::docId).toList());
        assertEquals("A", vectorHeavy.get(0).docId(),
                "向量权重 3 倍时，向量路的第一条应当稳居第一。实际: "
                        + vectorHeavy.stream().map(RagChunk::docId).toList());
    }

    @Test
    @DisplayName("站22-07：相似度与融合分是两个数 —— 融合不能覆盖向量相似度")
    void fusionDoesNotOverwriteSimilarity() {
        List<RagChunk> vector = List.of(chunk("A", 0.82, "向量"));

        List<RagChunk> fused = RrfFusion.fuse(List.of(vector), new double[]{1, 1}, 60, 3);

        assertEquals(0.82, fused.get(0).score(), "向量相似度必须原样保留");
        assertTrue(fused.get(0).fusionScore() != null, "融合分是另一个数");
    }
}
