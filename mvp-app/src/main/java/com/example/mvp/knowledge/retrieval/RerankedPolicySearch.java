package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.retrieval.rerank.RerankClient;
import com.example.mvp.knowledge.retrieval.rerank.RerankedChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 23：<b>精排 + 证据闸门</b> —— 检索链路的最后一段。
 *
 * <h3>整条漏斗（照参考实现的形状，但不用它的百炼 Key）</h3>
 * <pre>
 *   各通道召回（向量路 + 关键词路）
 *        → RRF 融合（站 22）
 *        → 候选池上限 candidateLimit（参考实现: rerank-candidate-limit，默认 40）
 *        → 精排重排（参考实现: 百炼 rerank；本站: 本地 LLM 精排）
 *        → 证据闸门（min-score，按整批最高分判定；不合格整批丢弃）
 *        → 最终 topK
 * </pre>
 *
 * <h3>★ 三条语义边界</h3>
 * <ol>
 *   <li><b>精排不可用 ⇒ 保持原顺序</b>（不是「返回空」也不是「抛异常」）；
 *       精排是增益项，它挂掉不该让检索链断掉。</li>
 *   <li><b>闸门按【整批最高分】判定</b>，不合格<b>整批丢弃</b>（不是逐条过滤）：
 *       逐条过滤会把「差一点的真答案」也滤掉，而整批判定只问一句
 *       「这批里有没有真答案」。</li>
 *   <li><b>没有分可读 ⇒ 放行</b>：与参考实现同一条纪律 ——
 *       照拦等于在精排最不稳时关掉整条知识库侧，
 *       而且表现与「库里没资料」一模一样。</li>
 * </ol>
 *
 * <h3>为什么闸门默认是关的（minScore = 0）</h3>
 * <p>闸门一旦打开就会改变「未检索到」的含义 ⇒ 它必须<b>先被量过</b>才配开。
 * 本站的量法见站 23 文档：4 条「库里没有」的用例是否会被闸门拦掉、
 * 36 条有答案的用例是否会被误拦。</p>
 */
public class RerankedPolicySearch implements PolicySearch {

    private static final Logger log = LoggerFactory.getLogger(RerankedPolicySearch.class);

    private final PolicySearch base;
    private final RerankClient client;
    private final int candidateLimit;
    private final double minScore;

    public RerankedPolicySearch(PolicySearch base, RerankClient client,
                                int candidateLimit, double minScore) {
        this.base = base;
        this.client = client;
        this.candidateLimit = candidateLimit <= 0 ? 8 : candidateLimit;
        this.minScore = minScore < 0 ? 0 : minScore;
    }

    @Override
    public List<RagChunk> search(String query, int topK) {
        // ★ 漏斗不变式（参考实现有同样的校验）：送进精排的候选池不得小于最终条数
        int poolSize = Math.max(topK, candidateLimit);
        List<RagChunk> fused = base.search(query, poolSize);
        if (fused.isEmpty()) {
            return List.of();
        }
        List<RagChunk> candidates = fused.size() > candidateLimit
                ? fused.subList(0, candidateLimit) : fused;

        List<RerankedChunk> reranked = client == null ? null : client.rerank(query, candidates, topK);
        if (reranked == null || reranked.isEmpty()) {
            if (candidates.size() <= 1) {
                // 只有一条候选 ⇒ 排序没有意义（省掉一次模型调用），不是「不可用」
                log.debug("[rerank] 只有 {} 条候选 —— 无需精排", candidates.size());
            } else {
                // ★ 精排不可用 ⇒ 保持召回顺序（降级，而不是断链）
                log.warn("[rerank] 精排不可用（provider={}）—— 保持召回顺序，{} 条",
                        client == null ? "none" : client.provider(), candidates.size());
            }
            return fused.subList(0, Math.min(topK, fused.size()));
        }

        if (minScore > 0) {
            double top = topScore(reranked);
            if (top < minScore) {
                // ★ 整批丢弃：这一批里没有「真答案」⇒ 工具会说「未检索到」
                log.info("[rerank] 证据闸门：最高精排分 {} < 下限 {} ⇒ 整批丢弃 {} 条",
                        top, minScore, reranked.size());
                return List.of();
            }
        }

        List<RerankedChunk> ordered = orderByRelevance(reranked);
        int limit = Math.min(topK, ordered.size());
        List<RagChunk> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add(ordered.get(i).chunk());
        }
        return out;
    }

    /**
     * ★ 排序规则：<b>判为相关的排前面；同一组内保持精排器给的顺序</b>。
     *
     * <p>为什么要在这里再排一次（精排器不是已经排过了吗）：
     * 排序语义属于<b>检索链路</b>，不该由某个精排实现各自决定 ——
     * 换成一个「只给判定、不排序」的实现（或者模型只回了几条）时，
     * 链路行为必须一样。<b>排序是稳定的</b>（{@code List.sort} 是 TimSort）⇒
     * 组内顺序不变。</p>
     */
    private static List<RerankedChunk> orderByRelevance(List<RerankedChunk> reranked) {
        List<RerankedChunk> ordered = new ArrayList<>(reranked);
        // ⚠️ 用显式比较器：relevant 是 boolean，不能直接喂给 Comparator.comparing（要装箱推断）
        ordered.sort((a, b) -> Boolean.compare(b.relevant(), a.relevant()));
        return ordered;
    }

    /** 整批最高精排分（全批缺分 ⇒ 0）。 */
    private static double topScore(List<RerankedChunk> chunks) {
        double top = 0;
        for (RerankedChunk chunk : chunks) {
            if (chunk.score() != null && chunk.score() > top) {
                top = chunk.score();
            }
        }
        return top;
    }
}
