package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.entity.KnowledgePO;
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
 * ★ 站 19 起：<b>知识入库</b>的用例（离线）。
 *
 * <h3>★ 站 30：入库这层<b>不再切块</b></h3>
 * <p>站 19~29 的语义是「规则行 → 按字符/段落再切一刀 → 向量表」；
 * 站 30 起只有一套切分（由文档结构决定，在分块内核里做）⇒
 * <b>入库只负责「把块变成向量行」</b>。</p>
 *
 * <p>验四件事：</p>
 * <ol>
 *   <li><b>入库前先清索引</b> —— 向量表是派生索引，不清就会留下旧分块
 *       （框架的 Document 主键是内容哈希，内容一改 id 就变 ⇒ 旧行不会被覆盖）；</li>
 *   <li><b>块与来源标注</b> —— 每个向量行都带 docId / chunkId / 标题·分类·来源·章节路径；</li>
 *   <li><b>向量文本用 embedding_text</b>（章节路径 + 正文），不是展示文本；</li>
 *   <li><b>长块不被这层切开</b> —— 切开语义单元是分块内核的职责（切点落在结构边界）。</li>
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

    /** 一个块（★ 站 30：块已经是切好的，doc_id 就是文档 id，块之间靠 chunkIndex 区分）。 */
    private static KnowledgePO block(String docId, int chunkIndex, String title, String content,
                                     String category, String embeddingText, String outlinePath) {
        KnowledgePO po = new KnowledgePO();
        po.setDocId(docId);
        po.setChunkIndex(chunkIndex);
        po.setTitle(title);
        po.setContent(content);
        po.setEmbeddingText(embeddingText);
        po.setOutlinePath(outlinePath);
        po.setSource("after-sales-policy.md");
        po.setCategory(category);
        return po;
    }

    @Test
    @DisplayName("站19-08：入库是【先写后删】—— 索引全程可用，没有「清空窗口」")
    void indexIsNeverEmptiedDuringIngest() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        List<Document> pruned = new ArrayList<>();
        Set<String> prunedDocIds = new LinkedHashSet<>();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge,
                (written, corpusDocIds) -> {
                    // ★ 断言：写库发生在删除之前（调用顺序 = 记录顺序）
                    assertTrue(!knowledge.added.isEmpty(), "清理旧分块时本次写入必须已经完成");
                    pruned.addAll(written);
                    prunedDocIds.addAll(corpusDocIds);
                });

        int chunks = service.ingest(List.of(block("kb-refund-arrival", 0, "退款到账时间",
                "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", "退款", null, null)));

        assertEquals(1, chunks, "一个块就是一条向量行");
        assertEquals(1, pruned.size(), "清理步骤拿到的就是本次写入的分块");
        assertTrue(prunedDocIds.contains("kb-refund-arrival"), "语料的 doc_id 要交给清理步骤");
    }

    @Test
    @DisplayName("站28-10：增量入库只碰【这个文档】的分块（不动别的文档的索引）")
    void incrementalIngestOnlyTouchesItsOwnDocument() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        List<String> prunedDocs = new ArrayList<>();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge,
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
                List.of(block("doc-abc", 0, "退款到账时间",
                        "退款审核通过后 3 个工作日内原路返回。", "退款", null, null)));

        assertEquals(1, chunks, "一个块应当就是一条向量行");
        assertEquals(List.of("doc-abc"), prunedDocs, "只清理这个文档的分块");
        assertEquals(1, knowledge.added.size());
        assertEquals("doc-abc", knowledge.added.get(0).getMetadata().getDocId(),
                "向量行的 doc_id 是块的 doc_id（★ 站 30：不再有 <docId>-rN 那种形状）");
    }

    @Test
    @DisplayName("站19-09：向量行带 docId / chunkId 与标题·分类·来源（答复要能说「依据平台规则」）")
    void chunksCarryProvenance() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, (written, corpusDocIds) -> { });

        service.ingest(List.of(block("kb-refund-arrival", 0, "退款到账时间",
                "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。", "退款", null, null)));

        assertEquals(1, knowledge.added.size());
        Document document = knowledge.added.get(0);
        assertEquals("kb-refund-arrival", document.getMetadata().getDocId(), "来源锚点必须是 doc_id");
        assertEquals("c0", document.getMetadata().getChunkId(), "块序号");
        assertEquals("退款到账时间", document.getMetadata().getPayloadValue("title"), "标题要带进 payload");
        assertEquals("退款", document.getMetadata().getPayloadValue("category"), "分类要带进 payload");
        assertEquals("after-sales-policy.md", document.getMetadata().getPayloadValue("source"), "来源文件要带进 payload");
    }

    @Test
    @DisplayName("站30-12：★ 向量文本用 embedding_text（章节路径 + 正文），不是展示文本")
    void embeddingTextIsUsedForTheVector() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, (written, corpusDocIds) -> { });

        service.ingest(List.of(block("kb-refund-arrival", 0, "退款到账时间",
                "退款审核通过后 3 个工作日内原路返回。", "退款",
                "售后政策 / 退款到账时间\n退款审核通过后 3 个工作日内原路返回。",
                "售后政策 / 退款到账时间")));

        Document document = knowledge.added.get(0);
        io.agentscope.core.message.ContentBlock content = document.getMetadata().getContent();
        String vectorText = content instanceof io.agentscope.core.message.TextBlock text
                ? text.getText() : String.valueOf(content);
        assertTrue(vectorText.startsWith("售后政策 / 退款到账时间"),
                "向量文本要以章节路径开头（章节上下文只存在于向量文本里）：" + vectorText);
        assertEquals("售后政策 / 退款到账时间",
                document.getMetadata().getPayloadValue("outline_path"), "章节路径也要进 payload");
    }

    @Test
    @DisplayName("站30-13：★ 长块不被入库这层切开（切开语义单元是分块内核的职责）")
    void longBlockIsNotSplitHere() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, (written, corpusDocIds) -> { });

        String longContent = "退款审核通过后，款项将在 3 个工作日内原路返回至原支付账户。"
                + "银行卡到账时间可能再延迟 1-2 个工作日。"
                + "超过 30 天的退款需要人工客服复核。";
        int chunks = service.ingest(List.of(block("kb-refund-arrival", 0, "退款到账时间",
                longContent, "退款", null, null)));

        assertEquals(1, chunks, "★ 站 30：入库这层不再切块（站 19 的同款用例期望 >1）");
        assertEquals("c0", knowledge.added.get(0).getMetadata().getChunkId());
    }

    @Test
    @DisplayName("站19-11：语料为空时不该写库")
    void emptyCorpusWritesNothing() {
        RecordingKnowledge knowledge = new RecordingKnowledge();
        KnowledgeIngestService service = new KnowledgeIngestService(knowledge, (written, corpusDocIds) -> { });

        int chunks = service.ingest(List.of());

        assertEquals(0, chunks);
        assertTrue(knowledge.added.isEmpty(), "没有语料就不该有分块");
    }
}
