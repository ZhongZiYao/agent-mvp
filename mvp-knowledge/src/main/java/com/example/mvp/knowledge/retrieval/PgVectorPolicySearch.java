package com.example.mvp.knowledge.retrieval;

import com.example.mvp.core.config.RagProperties;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.RetrieveConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 19：<b>向量召回的生产实现</b> —— 包住框架的 {@code Knowledge}。
 *
 * <h3>本类只做三件事</h3>
 * <ol>
 *   <li>把 {@link RagChunk} ↔ 框架的 {@code Document} 来回翻译；</li>
 *   <li>把配置里的 topK / 阈值传进 {@code RetrieveConfig}；</li>
 *   <li>把框架的 {@code Mono} 阻塞取值（<b>工具是同步的</b>）。</li>
 * </ol>
 * <p><b>向量库、嵌入、切块、距离排序全是框架的</b>（见 {@code RagConfig}）。</p>
 *
 * <h3>⚠️ 阈值为什么显式传</h3>
 * <p>【实测】框架的 {@code SimpleKnowledge#retrieve} 内部有一道
 * 「score &lt; RetrieveConfig#getScoreThreshold ⇒ 丢弃」的过滤，
 * <b>默认阈值是 0.5</b>（实测打印过）。不显式传的话，阈值就藏在框架默认值里 ——
 * 「相关问题能召回、无关问题召不回」这条性质就不可控。
 * ⇒ 本站把它提到配置里，并且<b>在单测里显式断言</b>。</p>
 */
public class PgVectorPolicySearch implements PolicySearch {

    private static final Logger log = LoggerFactory.getLogger(PgVectorPolicySearch.class);

    private final Knowledge knowledge;
    private final RagProperties properties;

    public PgVectorPolicySearch(Knowledge knowledge, RagProperties properties) {
        this.knowledge = knowledge;
        this.properties = properties;
    }

    @Override
    public List<RagChunk> search(String query, int topK) {
        // ★ 站 27（漏斗第一段）：召回【按 recallBudget】，返回【按调用方的 topK】
        //   ⇒ 漏斗把「要召回多少」与「要返回几条」解耦了
        //   （以前两者是同一个 topK ⇒ 模型多要几条，检索就少召几条）。
        List<RagChunk> raw = searchRaw(query, Math.max(topK, properties.resolvedRecallBudget()));
        if (raw.size() <= 1) {
            return raw;
        }
        // ★ 相对阈值（score margin）：绝对阈值挡不住「主题相邻但不是答案」的那几条。
        //   【实测】本项目 24 条政策的语料上，问「退款的钱多久能到账」时，
        //   退货时限/运费险规则也有 0.67，而真正的答案是 0.82
        //   ⇒ 绝对阈值（0.6/0.65）分不开，**差值（0.15）才分得开**。
        //   ⚠️ 阈值扫描（2026-12-09 实测）：绝对阈值 0.45~0.65 的召回一模一样，
        //   而这里裁掉的正是「排第一的不是标准答案、但标准答案还在列表里」的那几条
        //   ⇒ **阈值救不了排序**，那 4 条近邻干扰要靠混合召回 + 精排解决。
        double top = raw.get(0).score() == null ? Double.MAX_VALUE : raw.get(0).score();
        double floor = top - properties.resolvedScoreMargin();
        List<RagChunk> kept = new ArrayList<>(raw.size());
        for (RagChunk chunk : raw) {
            Double score = chunk.score();
            // 框架按相似度降序返回 ⇒ 后面的只会更低 ⇒ 可以直接 break
            if (score != null && score < floor) {
                break;
            }
            kept.add(chunk);
        }
        log.debug("[rag] 召回 {} 条（原始 {} 条，阈值 {} / 相对下限 {}）：query={}",
                kept.size(), raw.size(), properties.resolvedScoreThreshold(), floor, query);
        // 漏斗第三段：最终只给调用方要的那么多
        return kept.size() > topK ? kept.subList(0, topK) : kept;
    }

    /**
     * ★ 评测用：<b>未经相对阈值裁剪</b>的原始召回（只过绝对阈值）。
     *
     * <h3>为什么要单独暴露</h3>
     * <p>因为「相对阈值」是<b>在检索之后</b>做的裁剪 ⇒
     * 直接量裁剪后的列表会得到一个<b>随 margin 变义的指标</b>：
     * margin=0 时它退化成 Recall@1，margin 变大时它又变成「召回列表内的召回」。
     * <b>调 margin 时这种指标不可比</b>。</p>
     *
     * <p>⇒ 评测分两个口径：<b>rawRecall@k</b>（向量检索自己的 top-k）与
     * <b>裁剪后返回列表内的命中</b>（用户真正看到的那一份）。</p>
     */
    public List<RagChunk> searchRaw(String query, int topK) {
        RetrieveConfig config = RetrieveConfig.builder()
                .limit(topK <= 0 ? properties.resolvedRecallBudget() : topK)
                .scoreThreshold(properties.resolvedScoreThreshold())
                .build();
        // ⚠️ 阻塞取值：工具是同步方法（@Tool 注解的签名是同步的）。
        //    检索不可用时这里会抛异常 —— 由调用方降级到关键词直查。
        List<Document> documents = knowledge.retrieve(query, config).block();
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        List<RagChunk> chunks = new ArrayList<>(documents.size());
        for (Document document : documents) {
            chunks.add(toChunk(document));
        }
        return chunks;
    }

    /** 框架的 Document → 本站的 RagChunk。 */
    private static RagChunk toChunk(Document document) {
        var metadata = document.getMetadata();
        return new RagChunk(
                metadata.getDocId(),
                metadata.getChunkId(),
                string(metadata, "title"),
                string(metadata, "category"),
                string(metadata, "source"),
                metadata.getContentText(),
                document.getScore());
    }

    /** 从 payload 里取一个字符串字段（取不到就是空串）。 */
    private static String string(io.agentscope.core.rag.model.DocumentMetadata metadata, String key) {
        Object value = metadata.getPayloadValue(key);
        return value == null ? "" : String.valueOf(value);
    }
}
