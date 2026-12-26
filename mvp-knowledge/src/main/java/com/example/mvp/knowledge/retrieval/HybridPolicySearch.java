package com.example.mvp.knowledge.retrieval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 22：<b>混合检索</b> —— 向量路 + 关键词路，用 RRF 融合。
 *
 * <h3>为什么两路都要</h3>
 * <p>【实测，站 21】纯向量路的短板很具体：4 条近邻干扰里，
 * <b>错的那条分数比对的那条还高</b>（0.70~0.74）⇒
 * 这是<b>排序</b>问题，<b>阈值救不了</b>（绝对阈值 0.45~0.65 的召回一模一样）。</p>
 *
 * <p>而关键词路恰好擅长向量路不擅长的：<b>字面精确名词</b>
 * （「运费险」「发票」「换货次数」这类专有词）⇒ 两路互补。</p>
 *
 * <h3>⚠️ 两条语义边界</h3>
 * <ol>
 *   <li><b>「没命中」与「检索不可用」必须分开</b>：两路都空 ⇒ 未检索到；
 *       有路挂掉且没有别的路能答 ⇒ 抛出去（工具层据此说「服务暂时不可用」，
 *       而不是说成「平台没这条政策」——把故障说成事实是最坏的一种错）；</li>
 *   <li><b>融合分不是相似度</b>：RRF 分只用于排序，模型看到的是向量相似度
 *       （关键词路命中时相似度为空，工具会标「关键词命中」）。</li>
 * </ol>
 */
public class HybridPolicySearch implements PolicySearch {

    private static final Logger log = LoggerFactory.getLogger(HybridPolicySearch.class);

    private final PolicySearch vectorSearch;
    private final KeywordChannel keywordChannel;
    private final double vectorWeight;
    private final double keywordWeight;
    private final int rrfK;
    /**
     * ★ 站 27：每通道的召回预算（漏斗第一段）。
     *
     * <p>混合路自己决定「召回多少」⇒ <b>不再由调用方的 topK 决定</b>：
     * 调用方要几条（第三段）不该反过来把召回也限住。</p>
     */
    private final int recallBudget;

    public HybridPolicySearch(PolicySearch vectorSearch, KeywordChannel keywordChannel,
                              double vectorWeight, double keywordWeight, int rrfK) {
        this(vectorSearch, keywordChannel, vectorWeight, keywordWeight, rrfK, 0);
    }

    public HybridPolicySearch(PolicySearch vectorSearch, KeywordChannel keywordChannel,
                              double vectorWeight, double keywordWeight, int rrfK,
                              int recallBudget) {
        this.vectorSearch = vectorSearch;
        this.keywordChannel = keywordChannel;
        this.vectorWeight = vectorWeight;
        this.keywordWeight = keywordWeight;
        this.rrfK = rrfK;
        this.recallBudget = recallBudget;
    }

    @Override
    public List<RagChunk> search(String query, int topK) {
        List<List<RagChunk>> channels = new ArrayList<>(2);
        // ★ 权重必须【跟着路走】，不能跟着【列表位置】走：
        //   向量路空/挂掉时，channels 里只剩关键词路 —— 若按位置取权重，
        //   关键词路会继承向量路的 3 倍权重（本次自测发现的错配）。
        //   排序上看不出来（单路内部名次不变），但融合分会虚高 3 倍，
        //   将来加第三路时更会错配 ⇒ 这里按路收集权重。
        List<Double> weights = new ArrayList<>(2);
        boolean vectorFailed = false;
        boolean keywordFailed = false;

        // ★ 站 27（漏斗第一段）：两条通道都按 recallBudget 召回
        int recall = Math.max(topK, recallBudget);
        try {
            List<RagChunk> vector = vectorSearch == null ? List.of() : vectorSearch.search(query, recall);
            if (!vector.isEmpty()) {
                channels.add(vector);
                weights.add(vectorWeight);
            }
        } catch (RuntimeException e) {
            vectorFailed = true;
            log.warn("[rag] 向量路不可用（{}）—— 关键词路接管", e.getMessage());
        }

        try {
            List<RagChunk> keyword = keywordChannel == null ? List.of()
                    : keywordChannel.search(query, recall);
            if (!keyword.isEmpty()) {
                channels.add(keyword);
                weights.add(keywordWeight);
            }
        } catch (RuntimeException e) {
            keywordFailed = true;
            log.warn("[rag] 关键词路不可用（{}）", e.getMessage());
        }

        if (channels.isEmpty()) {
            if (vectorFailed || keywordFailed) {
                // ★ 有路挂了且没有别的路能答 ⇒ 这是「检索不可用」，不是「库里没有」
                throw new IllegalStateException("向量路与关键词路都不可用");
            }
            return List.of();
        }

        double[] weightArray = weights.stream().mapToDouble(Double::doubleValue).toArray();
        List<RagChunk> fused = RrfFusion.fuse(channels, weightArray, rrfK, topK);
        log.debug("[rag] 混合召回：{} 路命中 ⇒ {} 条（k={}）", channels.size(), fused.size(), rrfK);
        return fused;
    }
}
