package com.example.mvp.service.rag;

import com.example.mvp.config.RagProperties;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.RetrieveConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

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
@Component
@ConditionalOnProperty(name = {"mvp.rag.enabled", "mvp.datasource.enabled"}, havingValue = "true")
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
        RetrieveConfig config = RetrieveConfig.builder()
                .limit(topK <= 0 ? properties.resolvedTopK() : topK)
                .scoreThreshold(properties.resolvedScoreThreshold())
                .build();
        // ⚠️ 阻塞取值：工具是同步方法（@Tool 注解的签名是同步的）。
        //    检索不可用时这里会抛异常 —— 由调用方降级到关键词直查。
        List<Document> documents = knowledge.retrieve(query, config).block();
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        // ★ 相对阈值（score margin）：绝对阈值挡不住「主题相邻但不是答案」的那几条。
        //   【实测】本项目 4 条政策同属售后域，跨政策的相似度基线就有 0.67
        //   （问「退款的钱多久能到账」时，退货时限/运费险规则也是 0.67），
        //   而真正的答案是 0.82 ⇒ 绝对阈值（0.6/0.65）分不开，
        //   差值（0.15）才分得开 ⇒ 只保留与首名差距在 margin 以内的分块。
        //   ⚠️ 这是【本语料】上的测量值，换语料要重新量。
        double top = documents.get(0).getScore() == null ? Double.MAX_VALUE
                : documents.get(0).getScore();
        double floor = top - properties.resolvedScoreMargin();
        List<RagChunk> chunks = new ArrayList<>(documents.size());
        for (Document document : documents) {
            Double score = document.getScore();
            // 框架按相似度降序返回 ⇒ 后面的只会更低 ⇒ 可以直接 break
            if (score != null && score < floor) {
                break;
            }
            chunks.add(toChunk(document));
        }
        log.debug("[rag] 召回 {} 条（阈值 {} / 相对下限 {}）：query={}",
                chunks.size(), properties.resolvedScoreThreshold(), floor, query);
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
