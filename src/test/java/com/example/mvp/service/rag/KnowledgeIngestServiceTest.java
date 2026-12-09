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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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
        return new RagProperties(true, null, null, 1024, "cs_knowledge_vector", 3, 10, 0.6, 0.10,
                chunkSize, chunkOverlap, true, "bigram", 20, 3.0, 1.0, 1.6, 2);
    }

    private static RagProperties properties(int chunkSize) {
        return properties(chunkSize, 10);
    }

    @Test
    @DisplayName("站19-08：入库是【先写后删】—— 索引全程可用，没有「清空窗口」")
    void indexIsNeverEmptiedDuringIngest() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        List<Document> pruned = new ArrayList<>();
        Set<String> prunedDocIds = new LinkedHashSet<>();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(300),
                (written, corpusDocIds) -> {
                    // ★ 断言：写库发生在删除之前（调用顺序 = 记录顺序）
                    assertTrue(!knowledge.added.isEmpty(), "清理旧分块时本次写入必须已经完成");
                    pruned.addAll(written);
                    prunedDocIds.addAll(corpusDocIds);
                });

        int chunks = service.ingest(List.of(policy("kb-refund-arrival", "退款到账时间",
                "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", "退款")));

        assertEquals(1, chunks, "一条短政策应当就是一个分块");
        assertEquals(1, pruned.size(), "清理步骤拿到的就是本次写入的分块");
        assertTrue(prunedDocIds.contains("kb-refund-arrival"), "语料的 doc_id 要交给清理步骤");
    }

    @Test
    @DisplayName("站28-10：增量入库只碰【这个文档】的分块（不动别的文档的索引）")
    void incrementalIngestOnlyTouchesItsOwnDocument() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        List<String> prunedDocs = new ArrayList<>();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(300),
                new KnowledgeIngestService.IndexPruner() {
                    @Override
                    public void prune(List<Document> written, Set<String> corpusDocIds) {
                        // 全量口径不该被增量路径调用
                    }

                    @Override
                    public void pruneDoc(String docId, List<Document> written) {
                        prunedDocs.add(docId);
                    }
                });

        int chunks = service.ingestDoc("doc-abc",
                List.of(policy("doc-abc-r0", "退款到账时间", "退款审核通过后 3 个工作日内原路返回。", "退款")));

        assertEquals(1, chunks, "一条短规则应当就是一个分块");
        assertEquals(List.of("doc-abc"), prunedDocs, "只清理这个文档的分块");
        assertEquals(1, knowledge.added.size());
        assertEquals("doc-abc-r0", knowledge.added.get(0).getMetadata().getDocId(),
                "分块的 doc_id 是规则行的 id（带文档前缀）");
    }

    @Test
    @DisplayName("站19-09：分块带 docId / chunkId 与标题·分类·来源（答复要能说「依据平台规则」）")
    void chunksCarryProvenance() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, properties(300),
                (written, corpusDocIds) -> { });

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
                (written, corpusDocIds) -> { });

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
                (written, corpusDocIds) -> { });

        int chunks = service.ingest(List.of());

        assertEquals(0, chunks);
        assertTrue(knowledge.added.isEmpty(), "没有语料就不该有分块");
    }
}
