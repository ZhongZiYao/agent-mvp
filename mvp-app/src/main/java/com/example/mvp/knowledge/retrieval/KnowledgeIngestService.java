package com.example.mvp.knowledge.retrieval;

import com.example.mvp.knowledge.entity.KnowledgePO;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 19 起：<b>知识入库</b> —— 把<b>块</b>写进向量表。
 *
 * <h3>★ 站 30：这里不再切块</h3>
 * <pre>
 *   站 19~29：cs_knowledge（规则行）→ TextChunker(PARAGRAPH) → 向量表
 *   站 30  ：cs_knowledge（【块】）────────────────────────→ 向量表
 * </pre>
 * <p>★ 站 30 起<b>只有一套切分</b>（由文档结构决定，在分块内核里做），
 * 入库这层只负责「把块变成向量行」⇒
 * <b>同一份内容不会再被切两次</b>（站 29 的两段式切分正是碎行的来源）。</p>
 *
 * <h3>★ 向量文本 vs 展示文本</h3>
 * <p>向量表里存的是<b>向量文本</b>（章节路径 + 正文），展示文本在 {@code cs_knowledge.content}。
 * 这与参考实现的 {@code content} / {@code embedding_text} 两列同构。</p>
 *
 * <h3>★ 顺序：<b>先写后删</b>，不是「先清空再写」</h3>
 * <p>【实测，javap】框架的 {@code Document} 主键 id 是
 * <b>由 doc_id + chunk_id + 内容哈希算出来的</b> ⇒ <b>内容一改，id 就变</b>，
 * 旧行<b>不会被 upsert 覆盖</b>，而是留在表里变成孤儿（召回时会被当成另一条政策）。</p>
 * <p>两个方案对比：</p>
 * <ul>
 *   <li><b>① 先清空整表再写</b>：没有孤儿，但<b>中间有一小段「索引是空的」窗口</b>
 *       —— 那一瞬间的召回会返回空 ⇒ 工具会说「未检索到」⇒
 *       <b>把「索引正在重建」说成「没有这条政策」</b>。</li>
 *   <li><b>② 先 upsert 再删旧分块</b>（本站选的）：<b>索引全程可用</b>、没有空窗、
 *       多实例安全（写的是同一批 id，删的只是「本次没写的那几条」）。</li>
 * </ul>
 *
 * <h3>⚠️ 入库失败不许阻断应用启动</h3>
 * <p>embedding 服务（本地 Ollama）挂了就降级成关键词直查（工具层处理），
 * <b>不能让整个应用起不来</b> —— 「少一个外部依赖也能跑」是本项目一贯的纪律。</p>
 */
@Component
@ConditionalOnProperty(name = {"mvp.rag.enabled", "mvp.datasource.enabled"}, havingValue = "true")
public class KnowledgeIngestService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIngestService.class);

    /**
     * 清理旧分块的端口 —— <b>生产走 JDBC，测试给假实现</b>
     * （与 {@code KnowledgeService} 的窄查询端口同一套路：单测不连库）。
     */
    interface IndexPruner {

        /**
         * 删掉「本次没写入」的旧分块。
         *
         * @param written      本次写入的分块（它们的 id 就是「该保留的」）
         * @param corpusDocIds 本次语料覆盖的 doc_id（语料里已经删掉的文档，其分块也要删）
         */
        void prune(List<Document> written, Set<String> corpusDocIds);

        /**
         * ★ 站 28/30：<b>只清某一个文档的旧分块</b>（增量入库时用）。
         *
         * @param docId   文档 id
         * @param written 本次写入的分块（它们的 id 就是「该保留的」）
         */
        default void pruneDoc(String docId, List<Document> written) {
            // ★ 默认【不支持】而不是给个「差不多」的默认实现 ——
            //   悄悄按全量口径清理，会把别的文档的分块也删掉（事故很难查）。
            throw new UnsupportedOperationException("按文档清理旧分块必须由实现覆盖");
        }
    }

    private final Knowledge knowledge;
    private final IndexPruner pruner;

    @Autowired
    public KnowledgeIngestService(Knowledge knowledge,
                                  @Value("${mvp.rag.table:cs_knowledge_vector}") String table,
                                  DataSource dataSource) {
        this(knowledge, new JdbcIndexPruner(dataSource, table));
    }

    /** 单测用：直接给一个清理实现。 */
    public KnowledgeIngestService(Knowledge knowledge, IndexPruner pruner) {
        this.knowledge = knowledge;
        this.pruner = pruner;
    }

    /**
     * 全量入库：把<b>块</b>写进向量表（★ 站 30：不再切块）。
     *
     * @param blocks 块行（{@code cs_knowledge} 的行）
     * @return 写入的分块数
     */
    public int ingest(List<KnowledgePO> blocks) {
        List<Document> documents = new ArrayList<>();
        Set<String> docIds = new LinkedHashSet<>();
        for (KnowledgePO block : blocks) {
            documents.add(toDocument(block));
            docIds.add(block.getDocId());
        }
        if (documents.isEmpty()) {
            // 语料空了 ⇒ 索引也该空（否则召回到的是已经下架的政策）
            pruner.prune(List.of(), Set.of());
            return 0;
        }
        // ① 先写：upsert（框架是 ON CONFLICT DO UPDATE）—— 索引在这一刻是完整的
        knowledge.addDocuments(documents).block();
        // ② 再删旧分块：同 doc_id 下、id 不在本次集合里的
        //    （内容改了 ⇒ 框架的主键 id 变了 ⇒ 旧行不会被覆盖，会留成孤儿）
        pruner.prune(documents, docIds);
        log.info("[rag] 入库完成：{} 个块 ⇒ {} 条向量行", blocks.size(), documents.size());
        return documents.size();
    }

    /**
     * ★ 站 28/30：<b>按文档增量入库</b>（上传侧）。
     *
     * <p>只处理这一个文档的块 ⇒ <b>不动其它文档的索引</b>（全量重建会波及全表）。</p>
     *
     * @param docId  文档 id
     * @param blocks 该文档切出的块
     * @return 写入的分块数
     */
    public int ingestDoc(String docId, List<KnowledgePO> blocks) {
        List<Document> documents = new ArrayList<>();
        for (KnowledgePO block : blocks) {
            documents.add(toDocument(block));
        }
        if (documents.isEmpty()) {
            // 这个文档现在没有块 ⇒ 它的旧分块也要清掉（否则召回到的是已下架的内容）
            pruner.pruneDoc(docId, List.of());
            return 0;
        }
        // 先写后删：索引在这一刻是完整的（与全量入库同一纪律）
        knowledge.addDocuments(documents).block();
        pruner.pruneDoc(docId, documents);
        log.info("[rag] 增量入库：docId={} ⇒ {} 条向量行", docId, documents.size());
        return documents.size();
    }

    /**
     * ★ 站 28：删掉某个文档的向量分块（文档被删时用）。
     */
    public void deleteDoc(String docId) {
        pruner.pruneDoc(docId, List.of());
        log.info("[rag] 已清理文档的向量分块：docId={}", docId);
    }

    /**
     * 一个块 ⇒ 一条向量行。
     *
     * <p>★ 向量文本取 {@code embedding_text}（章节路径 + 正文），取不到才回落展示文本
     * —— 这正是参考实现把两者分成两列的原因：章节路径只存在于向量文本里，
     * 用展示文本重算会静默丢掉它。</p>
     */
    private Document toDocument(KnowledgePO block) {
        String embeddingText = block.getEmbeddingText();
        String text = embeddingText == null || embeddingText.isBlank()
                ? block.getContent()
                : embeddingText;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", nullSafe(block.getTitle()));
        payload.put("category", nullSafe(block.getCategory()));
        payload.put("source", nullSafe(block.getSource()));
        payload.put("outline_path", nullSafe(block.getOutlinePath()));
        payload.put("chunk_index", block.getChunkIndex() == null ? 0 : block.getChunkIndex());
        DocumentMetadata metadata = DocumentMetadata.builder()
                .content(TextBlock.builder().text(text).build())
                .docId(block.getDocId())
                .chunkId("c" + (block.getChunkIndex() == null ? 0 : block.getChunkIndex()))
                .payload(payload)
                .build();
        return new Document(metadata);
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    /**
     * ★ 生产实现：删旧分块（JDBC）。
     *
     * <p>两条删除：</p>
     * <ol>
     *   <li><b>语料里已经删掉的 doc_id</b> ⇒ 它的分块全删（否则召回到的是下架的政策）；</li>
     *   <li><b>同 doc_id 下、id 不在本次写入集合里的</b> ⇒ 旧版本分块（内容改了 ⇒
     *       框架的主键 id 变了 ⇒ 旧行不会被 upsert 覆盖）。</li>
     * </ol>
     */
    static final class JdbcIndexPruner implements IndexPruner {

        private final JdbcTemplate jdbcTemplate;
        private final String table;

        JdbcIndexPruner(DataSource dataSource, String table) {
            this.jdbcTemplate = new JdbcTemplate(dataSource);
            this.table = table;
        }

        @Override
        public void prune(List<Document> written, Set<String> corpusDocIds) {
            if (corpusDocIds.isEmpty()) {
                jdbcTemplate.update("delete from " + table);
                return;
            }
            // ① 语料里已经没有的 doc_id
            String placeholders = String.join(", ", Collections.nCopies(corpusDocIds.size(), "?"));
            jdbcTemplate.update("delete from " + table + " where doc_id not in (" + placeholders + ")",
                    corpusDocIds.toArray());
            // ② 同 doc_id 下、id 不在本次写入集合里的
            Map<String, Set<String>> writtenIds = new LinkedHashMap<>();
            for (Document document : written) {
                writtenIds.computeIfAbsent(document.getMetadata().getDocId(), key -> new LinkedHashSet<>())
                        .add(document.getId());
            }
            for (Map.Entry<String, Set<String>> entry : writtenIds.entrySet()) {
                if (entry.getValue().isEmpty()) {
                    continue;
                }
                String ids = String.join(", ", Collections.nCopies(entry.getValue().size(), "?"));
                List<Object> args = new ArrayList<>();
                args.add(entry.getKey());
                args.addAll(entry.getValue());
                jdbcTemplate.update("delete from " + table + " where doc_id = ? and id not in (" + ids + ")",
                        args.toArray());
            }
        }

        /**
         * ★ 站 28：只清某个文档的旧分块。
         *
         * <p>⚠️ 站 30 改了匹配口径：块的 {@code doc_id} 就是<b>文档 id</b>（不再有
         * {@code <docId>-rN} 这种带序号的形状）⇒ 用<b>等值</b>匹配，
         * 不会误伤别的文档的块。</p>
         */
        @Override
        public void pruneDoc(String docId, List<Document> written) {
            if (docId == null || docId.isBlank()) {
                return;
            }
            Set<String> keepIds = new LinkedHashSet<>();
            for (Document document : written) {
                keepIds.add(document.getId());
            }
            if (keepIds.isEmpty()) {
                jdbcTemplate.update("delete from " + table + " where doc_id = ?", docId);
                return;
            }
            String ids = String.join(", ", Collections.nCopies(keepIds.size(), "?"));
            List<Object> args = new ArrayList<>();
            args.add(docId);
            args.addAll(keepIds);
            jdbcTemplate.update("delete from " + table + " where doc_id = ? and id not in (" + ids + ")",
                    args.toArray());
        }
    }
}
