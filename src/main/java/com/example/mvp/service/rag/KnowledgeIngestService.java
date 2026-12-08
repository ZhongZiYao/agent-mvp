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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * <h3>⚠️ 为什么每次入库前先清空向量表</h3>
 * <p>【实测，javap】框架的 {@code Document} 主键 id 是
 * <b>由 doc_id + chunk_id + 内容哈希算出来的</b> ⇒ <b>内容一改，id 就变</b>，
 * 旧行不会被 upsert 覆盖，而是<b>留在表里变成孤儿</b>（召回时会被当成另一条政策）。
 * ⇒ 向量表被当成<b>可重建的派生索引</b>：每次入库先清空再重建。
 * 这也顺带保证「语料改了 ⇒ 索引一定同步」——不像 upsert 那样留残骸。</p>
 *
 * <h3>⚠️ 为什么入库失败不阻断应用启动</h3>
 * <p>embedding 服务（本地 Ollama）挂了就降级成关键词直查（工具层处理），
 * <b>不能让整个应用起不来</b> —— 「少一个外部依赖也能跑」是本项目一贯的纪律。</p>
 */
@Component
@ConditionalOnProperty(name = {"mvp.rag.enabled", "mvp.datasource.enabled"}, havingValue = "true")
public class KnowledgeIngestService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIngestService.class);

    /**
     * 清空向量索引的端口 —— <b>生产走 JDBC，测试给假实现</b>
     * （与 {@code KnowledgeService} 的窄查询端口同一套路：单测不连库）。
     */
    interface IndexCleaner {
        /** 清空向量表（它是派生索引，可重建）。 */
        void clean();
    }

    private final Knowledge knowledge;
    private final RagProperties properties;
    private final IndexCleaner cleaner;

    @Autowired
    public KnowledgeIngestService(Knowledge knowledge, RagProperties properties,
                                 DataSource dataSource,
                                 @Value("${mvp.rag.table:cs_knowledge_vector}") String table) {
        this(knowledge, properties,
                () -> new JdbcTemplate(dataSource).update("delete from " + table));
    }

    /** 单测用：直接给一个清索引的实现。 */
    KnowledgeIngestService(Knowledge knowledge, RagProperties properties, IndexCleaner cleaner) {
        this.knowledge = knowledge;
        this.properties = properties;
        this.cleaner = cleaner;
    }

    /**
     * 入库：把政策片段切块后写进向量表。
     *
     * @param policies 政策片段（{@code cs_knowledge} 的行）
     * @return 写入的分块数
     */
    public int ingest(List<KnowledgePO> policies) {
        clearIndex();

        List<Document> documents = new ArrayList<>();
        for (KnowledgePO policy : policies) {
            documents.addAll(toDocuments(policy));
        }
        if (documents.isEmpty()) {
            return 0;
        }
        // ★ 嵌入由 SimpleKnowledge 自己做（它内部会调 embeddingModel）——
        //   所以这里【不要】自己先 setEmbedding（会白算一遍）。
        knowledge.addDocuments(documents).block();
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

    /** 清空向量表（它是派生索引，可重建）。 */
    private void clearIndex() {
        cleaner.clean();
        log.debug("[rag] 向量索引已清空");
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}
