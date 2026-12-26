package com.example.mvp.knowledge.retrieval;

import com.example.mvp.core.config.RagProperties;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.model.RetrieveConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 19：<b>相对阈值（score margin）</b>的用例（离线）。
 *
 * <h3>为什么要有它</h3>
 * <p>【实测】本项目的 4 条政策同属售后域 ⇒ <b>跨政策的相似度基线就有 0.67</b>：
 * 问「退款的钱多久能到账」时，退货时限与运费险规则也有 0.67，
 * 而真正的答案是 0.82 ⇒ <b>绝对阈值（0.6 / 0.65）根本分不开</b>，
 * 分得开的是<b>差值</b>（0.15）。</p>
 *
 * <p>⇒ 只保留「与首名相差在 margin 以内」的分块，
 * 把主题相邻但不是答案的那几条挡在工具输出之外 ——
 * <b>不然模型很可能引用错那一条</b>（与站 18 的「模型抄错金额」同一类风险）。</p>
 */
class PgVectorPolicySearchTest {

    /** 假知识库：按给定的分数返回分块（框架的 Knowledge 是接口，可直接实现）。 */
    private static final class FakeKnowledge implements Knowledge {

        private final List<Double> scores;
        /** ★ 站 27：记录上一次检索用的 limit（用来验「召回按预算」）。 */
        private Integer lastLimit;

        FakeKnowledge(Double... scores) {
            this.scores = List.of(scores);
        }

        @Override
        public Mono<Void> addDocuments(List<Document> documents) {
            return Mono.empty();
        }

        @Override
        public Mono<List<Document>> retrieve(String query, RetrieveConfig config) {
            this.lastLimit = config.getLimit();
            java.util.List<Document> documents = new java.util.ArrayList<>();
            for (int i = 0; i < scores.size(); i++) {
                DocumentMetadata metadata = DocumentMetadata.builder()
                        .content(io.agentscope.core.message.TextBlock.builder()
                                .text("政策 " + i).build())
                        .docId("kb-" + i)
                        .chunkId("c0")
                        .payload(Map.of("title", "标题 " + i, "category", "退款",
                                "source", "after-sales-policy.md"))
                        .build();
                Document document = new Document(metadata);
                document.setScore(scores.get(i));
                documents.add(document);
            }
            return Mono.just(documents);
        }
    }

    private static RagProperties properties(double margin) {
        return new RagProperties(true, null, null, 1024, "cs_knowledge_vector", 3, 10, 0.6, margin,
                300, 50, true, "bigram", 20, 3.0, 1.0, 1.6, 2, null);
    }

    /**
     * ★ 站 27：<b>「召回按预算、返回按调用方」这条要钉住</b>。
     *
     * <p>【改造前的 bug】召回条数与最终条数共用一个 {@code topK}
     * ⇒ 模型多要几条，<b>召回就变少</b>（「要得多反而拿得少」）。</p>
     */
    @Test
    @DisplayName("站27-09：召回按 recallBudget（10），返回按调用方的 topK（3）")
    void recallsByBudgetButReturnsByCallerTopK() {
        FakeKnowledge knowledge = new FakeKnowledge(0.80, 0.80, 0.80, 0.80, 0.80,
                0.80, 0.80, 0.80, 0.80, 0.80);
        PgVectorPolicySearch search = new PgVectorPolicySearch(knowledge, properties(0.10));

        List<RagChunk> chunks = search.search("退货运费谁出", 3);

        assertEquals(10, knowledge.lastLimit, "检索的 limit 必须是召回预算（10），而不是调用方要的 3");
        assertEquals(3, chunks.size(), "返回给调用方的条数按它的 topK（3），实际: " + chunks.size());
    }

    @Test
    @DisplayName("站19-12：相对阈值 —— 落后首名太多的分块被丢掉（主题相邻但不是答案）")
    void distantChunksAreDropped() {
        // 【实测的真实分布】问「退款的钱多久能到账」：0.82 / 0.67 / 0.67
        PgVectorPolicySearch search = new PgVectorPolicySearch(
                new FakeKnowledge(0.82, 0.67, 0.67), properties(0.10));

        List<RagChunk> chunks = search.search("退款的钱多久能到账", 3);

        assertEquals(1, chunks.size(), "只应保留首名那一条，实际: " + chunks.size());
        assertEquals("kb-0", chunks.get(0).docId());
        assertTrue(chunks.get(0).score() > 0.8, "首名的相似度要带出来，实际: " + chunks.get(0).score());
    }

    @Test
    @DisplayName("站19-13：差距在 margin 以内的都保留 —— 别把并列的第二条误杀")
    void closeChunksAreKept() {
        // 0.80 / 0.75 / 0.74：三条都在 0.10 以内
        PgVectorPolicySearch search = new PgVectorPolicySearch(
                new FakeKnowledge(0.80, 0.75, 0.74), properties(0.10));

        List<RagChunk> chunks = search.search("退款", 3);

        assertEquals(3, chunks.size(), "并列的分块都要留着，实际: " + chunks.size());
    }

    @Test
    @DisplayName("站19-14：召回为空就是空 —— 不许自己造一条出来")
    void emptyRecallStaysEmpty() {
        PgVectorPolicySearch search = new PgVectorPolicySearch(new FakeKnowledge(), properties(0.10));

        assertTrue(search.search("今天天气怎么样", 3).isEmpty(),
                "没召回到就是空 —— 「没命中」与「有命中」必须分得开");
    }

    @Test
    @DisplayName("站19-15：召回结果带来源（docId / 标题 / 分类 / 来源文件）")
    void chunksCarryProvenance() {
        PgVectorPolicySearch search = new PgVectorPolicySearch(
                new FakeKnowledge(0.82), properties(0.10));

        RagChunk chunk = search.search("退款", 3).get(0);

        assertEquals("kb-0", chunk.docId());
        assertEquals("c0", chunk.chunkId());
        assertEquals("标题 0", chunk.title());
        assertEquals("退款", chunk.category());
        assertEquals("after-sales-policy.md", chunk.source());
    }
}
