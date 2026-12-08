package com.example.mvp.service.rag;

import com.example.mvp.config.RagProperties;
import com.example.mvp.dao.entity.KnowledgePO;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.RetrieveConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 19：<b>知识入库</b>的用例（离线）。
 *
 * <p>验三件事：</p>
 * <ol>
 *   <li><b>入库前先清索引</b> —— 向量表是派生索引，不清就会留下旧分块
 *       （框架的 Document 主键是内容哈希，内容一改 id 就变 ⇒ 旧行不会被覆盖）；</li>
 *   <li><b>切块与来源标注</b> —— 每个分块都带 docId / chunkId / 标题·分类·来源；</li>
 *   <li><b>短政策不切</b> —— 一条 40 字的规则就是一个分块（切块不是走过场）。</li>
 * </ol>
 *
 * <p><b>零外部依赖</b>：知识库给假实现（框架的 {@code Knowledge} 是接口）、
 * 清索引给假实现 ⇒ 不连库、不联网、不依赖本地 embedding 服务。</p>
 */
class KnowledgeIngestServiceTest {

    /** 假知识库：只记录被加进去的分块。 */
    private static final class RecordingKnowledge implements Knowledge {

        private final List<Document> added = new ArrayList<>();

        @Override
        public Mono<Void> addDocuments(List<Document> documents) {
            added.addAll(documents);
            return Mono.empty();
        }

        @Override
        public Mono<List<Document>> retrieve(String query, RetrieveConfig config) {
            return Mono.just(List.of());
        }
    }

    private static KnowledgePO policy(String docId, String title, String content, String category) {
        KnowledgePO po = new KnowledgePO();
        po.setDocId(docId);
        po.setTitle(title);
        po.setContent(content);
        po.setSource("after-sales-policy.md");
        po.setCategory(category);
        return po;
    }

    private static RagProperties properties(int chunkSize, int chunkOverlap) {
        return new RagProperties(true, null, null, 1024, "cs_knowledge_vector", 3, 0.6, 0.10,
                chunkSize, chunkOverlap);
    }

    private static RagProperties properties(int chunkSize) {
        return properties(chunkSize, 10);
    }

    @Test
    @DisplayName("站19-08：入库前先清索引 —— 向量表是可重建的派生索引")
    void indexIsCleanedBeforeIngest() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        AtomicBoolean cleaned = new AtomicBoolean(false);
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(300),
                () -> cleaned.set(true));

        int chunks = service.ingest(List.of(policy("kb-refund-arrival", "退款到账时间",
                "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", "退款")));

        assertTrue(cleaned.get(), "入库前必须清索引 —— 否则旧分块会残留成孤儿");
        assertEquals(1, chunks, "一条短政策应当就是一个分块");
    }

    @Test
    @DisplayName("站19-09：分块带 docId / chunkId 与标题·分类·来源（答复要能说「依据平台规则」）")
    void chunksCarryProvenance() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(300),
                () -> { });

        service.ingest(List.of(policy("kb-refund-arrival", "退款到账时间",
                "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", "退款")));

        assertEquals(1, knowledge.added.size());
        Document document = knowledge.added.get(0);
        assertEquals("kb-refund-arrival", document.getMetadata().getDocId(), "来源锚点必须是 doc_id");
        assertEquals("c0", document.getMetadata().getChunkId(), "分块序号");
        assertEquals("退款到账时间", document.getMetadata().getPayloadValue("title"), "标题要带进 payload");
        assertEquals("退款", document.getMetadata().getPayloadValue("category"), "分类要带进 payload");
        assertEquals("after-sales-policy.md", document.getMetadata().getPayloadValue("source"), "来源文件要带进 payload");
    }

    @Test
    @DisplayName("站19-10：长政策按段落切成多个分块 —— 切块不是走过场")
    void longPolicyIsSplitIntoChunks() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        // chunkSize=40 ⇒ 一段 40 字以上的政策会被切开
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(40),
                () -> { });

        String longPolicy = "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。"
                + "银行卡到账时间可能再延迟 1-2 个工作日。"
                + "超过 30 天的退款需要人工客服复核。";
        int chunks = service.ingest(List.of(policy("kb-refund-arrival", "退款到账时间",
                longPolicy, "退款")));

        assertTrue(chunks > 1, "长政策应当被切成多块，实际: " + chunks);
        assertEquals("c0", knowledge.added.get(0).getMetadata().getChunkId());
        assertEquals("c" + (chunks - 1),
                knowledge.added.get(chunks - 1).getMetadata().getChunkId(),
                "分块序号要连续");
    }

    @Test
    @DisplayName("站19-11：语料为空时不该写库")
    void emptyCorpusWritesNothing() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(300),
                () -> { });

        int chunks = service.ingest(List.of());

        assertEquals(0, chunks);
        assertTrue(knowledge.added.isEmpty(), "没有语料就不该有分块");
    }
}
