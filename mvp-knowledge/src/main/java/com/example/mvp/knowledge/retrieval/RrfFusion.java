package com.example.mvp.knowledge.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 22：<b>RRF（Reciprocal Rank Fusion）融合</b>。
 *
 * <h3>公式</h3>
 * <pre>
 *   score(doc) = Σ_通道 权重_通道 / (k + 名次_通道 + 1)
 * </pre>
 *
 * <h3>为什么用名次而不是分数</h3>
 * <p>两路的分数<b>量纲不同</b>：向量路是 cosine 相似度（0~1），
 * 关键词路是 IDF 加权得分（无上界）。
 * 直接加权求和 ⇒ 谁的分数量纲大谁说了算 ⇒ 没意义。
 * RRF 只用<b>名次</b>，两个量纲不用调和（这是它被广泛使用的原因，
 * 也是参考实现那边 {@code FusionPostProcessor} 用的同一套公式）。</p>
 *
 * <h3>⚠️ k 值不是常数</h3>
 * <p>教科书给 k=60（面向上千候选）。参考实现取 <b>20</b>，并在代码注释里给了理由：
 * 每通道候选只有 20~40 条时，k=60 会把头尾名次的分数差拉平（头部不再突出）。
 * ⇒ 本站 <b>把 k 做成配置项并实测扫描</b>，不拍脑袋。</p>
 *
 * <h3>★ 融合分的语义</h3>
 * <p>融合分是<b>名次型</b>的，<b>不可跨问句比较</b>（不同问句的名次分布不一样）。
 * 所以它只用于<b>排序</b>，<b>不当作相似度给模型看</b>（模型看的是向量相似度）。</p>
 */
public final class RrfFusion {

    private RrfFusion() {
    }

    /**
     * 融合多路召回结果。
     *
     * @param channels 各通道的召回列表（各自已按相关度降序）
     * @param weights  各通道的权重（与 channels 一一对应）
     * @param k        RRF 平滑常数
     * @param topK     最终保留几条
     * @return 融合后按融合分降序的片段（{@code fusionScore} 已填好）
     */
    public static List<RagChunk> fuse(List<List<RagChunk>> channels, double[] weights,
                                      int k, int topK) {
        Map<String, RagChunk> merged = new LinkedHashMap<>();
        Map<String, Double> fusionScores = new LinkedHashMap<>();
        Map<String, String> origins = new LinkedHashMap<>();

        for (int c = 0; c < channels.size(); c++) {
            List<RagChunk> chunks = channels.get(c);
            if (chunks == null || chunks.isEmpty()) {
                continue;
            }
            double weight = c < weights.length ? weights[c] : 1.0;
            for (int rank = 0; rank < chunks.size(); rank++) {
                RagChunk chunk = chunks.get(rank);
                String key = chunk.docId();
                double contribution = weight / (k + rank + 1.0);
                fusionScores.merge(key, contribution, Double::sum);
                // ★ 两路都命中 ⇒ origin 记成「向量+关键词」（这是混合检索的标志性收益）
                origins.merge(key, chunk.origin() == null ? "" : chunk.origin(),
                        (a, b) -> a.contains(b) || a.contains("+") ? a : a + "+" + b);
                merged.putIfAbsent(key, chunk);
            }
        }

        List<Map.Entry<String, Double>> ranked = new ArrayList<>(fusionScores.entrySet());
        ranked.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

        List<RagChunk> result = new ArrayList<>(Math.min(topK, ranked.size()));
        for (Map.Entry<String, Double> entry : ranked) {
            if (result.size() >= topK) {
                break;
            }
            RagChunk chunk = merged.get(entry.getKey());
            String origin = origins.get(entry.getKey());
            // ★ 分数语义要分清：score = 向量相似度（可能为 null），fusionScore = RRF 分
            result.add(new RagChunk(chunk.docId(), chunk.chunkId(), chunk.title(), chunk.category(),
                    chunk.source(), chunk.text(), chunk.score(),
                    origin == null || origin.isEmpty() ? chunk.origin() : origin,
                    entry.getValue()));
        }
        return result;
    }
}
