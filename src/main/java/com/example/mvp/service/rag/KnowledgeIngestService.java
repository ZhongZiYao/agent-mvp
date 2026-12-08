package com.example.mvp.service.rag;

import com.example.mvp.config.RagProperties;
import com.example.mvp.dao.entity.KnowledgePO;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.reader.SplitStrategy;
import io.agentscope.core.rag.reader.TextChunker;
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
 * ★ 站 19：<b>知识入库</b> —— 把政策片段切块、嵌入、写进向量表。
 *
 * <h3>数据流</h3>
 * <pre>
 *   cs_knowledge（业务真相：一条规则一行）
 *      └─ 切块（框架的 TextChunker，PARAGRAPH 策略）
 *           └─ 建 Document（doc_id / chunk_id / payload 带标题·分类·来源）
 *                └─ SimpleKnowledge.addDocuments
 *                     ├─ 嵌入（框架的 OllamaTextEmbedding）
 *                     └─ 写向量表（框架的 PgVectorStore，upsert）
 * </pre>
 *
 * <h3>★ 顺序：<b>先写后删</b>，不是「先清空再写」</h3>
 * <p>【实测，javap】框架的 {@code Document} 主键 id 是
 * <b>由 doc_id + chunk_id + 内容哈希算出来的</b> ⇒ <b>内容一改，id 就变</b>，
 * 旧行<b>不会被 upsert 覆盖</b>，而是留在表里变成孤儿（召回时会被当成另一条政策）。</p>
 * <p>两个方案对比：</p>
 * <ul>
 *   <li><b>① 先清空整表再写</b>：没有孤儿，但<b>中间有一小段「索引是空的」窗口</b>
 *       —— 那一瞬间的召回会返回空 ⇒ 工具会说「未检索到」⇒
 *       <b>把「索引正在重建」说成「没有这条政策」</b>。
 *       而且多实例部署时<b>每个实例启动都会清空整表</b> ⇒ 互相清、最后清赢。</li>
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
    }

    private final Knowledge knowledge;
    private final RagProperties properties;
    private final IndexPruner pruner;

    @Autowired
    public KnowledgeIngestService(Knowledge knowledge, RagProperties properties,
                                 DataSource dataSource,
                                 @Value("${mvp.rag.table:cs_knowledge_vector}") String table) {
        this(knowledge, properties, new JdbcIndexPruner(dataSource, table));
    }

    /** 单测用：直接给一个清理实现。 */
    KnowledgeIngestService(Knowledge knowledge, RagProperties properties, IndexPruner pruner) {
        this.knowledge = knowledge;
        this.properties = properties;
        this.pruner = pruner;
    }

    /**
     * 入库：把政策片段切块后写进向量表。
     *
     * @param policies 政策片段（{@code cs_knowledge} 的行）
     * @return 写入的分块数
     */
    public int ingest(List<KnowledgePO> policies) {
        List<Document> documents = new ArrayList<>();
        Set<String> docIds = new LinkedHashSet<>();
        for (KnowledgePO policy : policies) {
            documents.addAll(toDocuments(policy));
            docIds.add(policy.getDocId());
        }
        if (documents.isEmpty()) {
            // 语料空了 ⇒ 索引也该空（否则召回到的是已经下架的政策）
            pruner.prune(List.of(), Set.of());
            return 0;
        }
        // ① 先写：upsert（框架是 ON CONFLICT DO UPDATE）—— 索引在这一刻是完整的
        knowledge.addDocuments(documents).block();
        // ② 再删旧分块：同 doc_id 下、id 不在本次集合里的
        //    （政策内容改了 ⇒ 框架的主键 id 变了 ⇒ 旧行不会被覆盖，会留成孤儿）
        pruner.prune(documents, docIds);
        log.info("[rag] 入库完成：{} 条政策 ⇒ {} 个分块", policies.size(), documents.size());
        return documents.size();
    }

    /**
     * 一条政策 ⇒ 若干分块。
     *
     * <p><b>切块用框架的 {@code TextChunker}</b>（PARAGRAPH 策略）：
     * 政策是「一段话说一条规则」的形状，按段落切最自然；
     * 切块数 > 1 时 {@code chunk_id} 才有意义（c0/c1/…）。</p>
     */
    private List<Document> toDocuments(KnowledgePO policy) {
        List<String> chunks = TextChunker.chunkText(policy.getContent(),
                properties.resolvedChunkSize(), SplitStrategy.PARAGRAPH,
                properties.resolvedChunkOverlap());
        List<Document> documents = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            String chunkId = "c" + i;
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", nullSafe(policy.getTitle()));
            payload.put("category", nullSafe(policy.getCategory()));
            payload.put("source", nullSafe(policy.getSource()));
            DocumentMetadata metadata = DocumentMetadata.builder()
                    .content(TextBlock.builder().text(chunks.get(i)).build())
                    .docId(policy.getDocId())
                    .chunkId(chunkId)
                    .payload(payload)
                    .build();
            documents.add(new Document(metadata));
        }
        return documents;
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
     *   <li><b>同 doc_id 下、id 不在本次写入集合里的</b> ⇒ 旧版本分块（政策内容改了 ⇒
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
            String placeholders = String.join(",", Collections.nCopies(corpusDocIds.size(), "?"));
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
                String ids = String.join(",", Collections.nCopies(entry.getValue().size(), "?"));
                List<Object> args = new ArrayList<>();
                args.add(entry.getKey());
                args.addAll(entry.getValue());
                jdbcTemplate.update("delete from " + table + " where doc_id = ? and id not in (" + ids + ")",
                        args.toArray());
            }
        }
    }
}
