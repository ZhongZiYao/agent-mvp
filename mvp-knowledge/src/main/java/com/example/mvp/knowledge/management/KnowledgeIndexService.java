package com.example.mvp.knowledge.management;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import com.example.mvp.knowledge.chunk.ChunkerProperties;
import com.example.mvp.knowledge.chunk.ChunkingService;
import com.example.mvp.knowledge.chunk.model.Chunk;
import com.example.mvp.knowledge.parser.ParsedDocument;
import com.example.mvp.knowledge.parser.StructuredDocumentParser;
import com.example.mvp.knowledge.parser.registry.ParseProfile;
import com.example.mvp.knowledge.parser.registry.ParserRegistry;
import com.example.mvp.core.storage.FileStorage;
import com.example.mvp.knowledge.retrieval.KnowledgeIngestService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 30：<b>把一份上传的文档变成可检索的知识</b>
 * （解析 → 结构化 Block → 按结构切块 → 写块表 + 向量表）。
 *
 * <h3>★ 与站 28 的差别（一句话）</h3>
 * <pre>
 *   站 28：文档 → 纯文本 → 【按空行猜"哪句是规则"】→ 每条规则再切一刀 → 写规则行 + 向量表
 *   站 30：文档 → 【结构化 Block】→ 按类型切（切点落在结构边界）→ 按标题分节打包 → 写块行 + 向量表
 * </pre>
 * <p>★ 「规则」这个概念没了：知识表里存的是<b>块</b>，
 * 块的语义由<b>文档结构</b>决定（标题/段落/列表/表格），不由空行决定。</p>
 *
 * <h3>为什么块行要落 {@code cs_knowledge}（而不是只进向量表）</h3>
 * <p>关键词路（应用侧 IDF 加权 2-gram）读的就是这张表 ⇒ 文档不落成块行，
 * 就<b>只有向量路能查到它</b>（检索能力少一半），而且答复里也说不出「来源」。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
public class KnowledgeIndexService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIndexService.class);

    /** 章节路径的显示分隔符。 */
    private static final String OUTLINE_SEPARATOR = " / ";

    private final KnowledgeDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final FileStorage storage;
    private final ParserRegistry parserRegistry;
    private final ChunkingService chunkingService;
    private final ChunkerProperties chunkerProperties;
    private final KnowledgeIngestService ingestService;
    private final KnowledgeChunkWriter chunkWriter;

    /**
     * ★ 站 63：{@code ingestService} 是<b>可选</b>依赖（{@code @Nullable}）。
     *
     * <p>为什么：{@code KnowledgeIngestService} 被 {@code mvp.rag.enabled} 条件化，
     * 而本类被 {@code mvp.knowledge.enabled} 条件化 ⇒ 两个开关<b>不是同一个</b> ⇒
     * {@code mvp.rag.enabled=false} 时 Spring 找不到这个 bean ⇒
     * <b>构造器注入直接失败 ⇒ 整个应用起不来</b>（实测：NoSuchBeanDefinitionException）。</p>
     *
     * <p>而这与项目自己的约定冲突：{@code RagConfig} 的注释写着
     * 「关掉 RAG 时，应用要能<b>照常起来</b> —— 不装向量检索也能跑」⇒
     * <b>那是 bug，不是设计</b>。</p>
     *
     * <p>⇒ 依赖改成可选：没有它就<b>只写块行</b>（关键词路的语料照常可用），
     * 跳过向量写入 —— <b>降级，而不是起不来</b>。</p>
     */
    public KnowledgeIndexService(KnowledgeDocumentMapper documentMapper,
                                 KnowledgeMapper knowledgeMapper,
                                 FileStorage storage,
                                 ParserRegistry parserRegistry,
                                 ChunkingService chunkingService,
                                 ChunkerProperties chunkerProperties,
                                 @Nullable KnowledgeIngestService ingestService,
                                 KnowledgeChunkWriter chunkWriter) {
        this.documentMapper = documentMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.storage = storage;
        this.parserRegistry = parserRegistry;
        this.chunkingService = chunkingService;
        this.chunkerProperties = chunkerProperties;
        this.ingestService = ingestService;
        this.chunkWriter = chunkWriter;
    }

    /**
     * 索引结果。
     *
     * @param blockCount 写进块表的块数
     * @param chunkCount 写进向量表的分块数（★ 站 30：块本身就是分块 ⇒ 两者相等）
     */
    public record IndexResult(int blockCount, int chunkCount) {
    }

    /**
     * 处理一个文档：取文件 → 解析成块 → 按结构切块 → 写块行 + 增量索引。
     *
     * @param docId           文档 id
     * @param defaultCategory 默认分类（文档级；块级分类不再从正文里猜）
     * @return 处理结果
     */
    public IndexResult index(String docId, String defaultCategory) {
        KnowledgeDocumentDO document = documentMapper.selectOne(
                new LambdaQueryWrapper<KnowledgeDocumentDO>()
                        .eq(KnowledgeDocumentDO::getDocId, docId));
        if (document == null) {
            throw new IllegalArgumentException("文档不存在：" + docId);
        }

        // ① 取文件 → 解析成【结构化块】
        byte[] bytes;
        try (var content = storage.get(document.getFileUrl())) {
            bytes = content.readAllBytes();
        } catch (Exception e) {
            throw new IllegalStateException("取文件失败：" + e.getMessage(), e);
        }

        StructuredDocumentParser parser = parserRegistry.require(document.getMimeType(),
                ParseProfile.defaultProfile());
        ParsedDocument parsed = parser.parseStructured(bytes, document.getMimeType(),
                Map.of("sourceFile", document.getDocName() == null ? docId : document.getDocName(),
                        "documentId", docId));
        if (parsed.blocks().isEmpty()) {
            throw new IllegalStateException("文档里没解析出任何内容（空文件或格式不符）");
        }

        // ② 按结构切块（★ 切点落在结构边界，不是按字符硬切）
        List<Chunk> chunks = chunkingService.chunk(parsed.blocks(), chunkerProperties.resolvedBudget());
        if (chunks.isEmpty()) {
            throw new IllegalStateException("文档解析出了内容，但没有切出任何块");
        }

        // ③ 块行（关键词路的语料 + 来源锚点）
        List<KnowledgePO> blocks = new ArrayList<>(chunks.size());
        for (Chunk chunk : chunks) {
            KnowledgePO po = new KnowledgePO();
            po.setDocId(docId);
            po.setChunkIndex(chunk.index());
            po.setTitle(titleOf(chunk, document));
            po.setContent(chunk.content());
            po.setEmbeddingText(chunk.embeddingText());
            po.setOutlinePath(outlineOf(chunk));
            po.setContentHash(sha256(chunk.content()));
            po.setSource(document.getDocName());
            po.setCategory(defaultCategory);
            blocks.add(po);
        }
        // ★ 单独一个 Bean 写（事务代理才生效：删旧 + 写新必须同一事务）
        chunkWriter.replace(docId, blocks);

        // ④ 增量索引（只碰这个文档的分块）
        // ★ 站 63：向量路关掉时没有 KnowledgeIngestService ⇒ 只写块行、跳过向量写入
        //   （块行是【关键词路】的语料 ⇒ 政策工具照样查得到 ⇒ 降级，不是失能）
        int written = 0;
        if (ingestService != null) {
            written = ingestService.ingestDoc(docId, blocks);
        } else {
            log.warn("[knowledge] 向量检索已关闭（mvp.rag.enabled=false）⇒ 只写块行，关键词路可用：docId={}", docId);
        }

        log.info("[knowledge] 索引完成：docId={} ⇒ {} 个块 / {} 条解析块", docId, blocks.size(), written);
        return new IndexResult(blocks.size(), written);
    }

    /**
     * ★ 站 30：删掉一个文档的【块行 + 向量分块】。
     *
     * <p>★ 顺序：先删向量分块、再删块行 —— 反过来的话，
     * 块行没了但分块还在 ⇒ 召回到的是「已经没有出处」的内容。</p>
     */
    public void deleteDocument(String docId) {
        // ★ 站 63：同上 —— 没有向量路就没有向量分块要删
        if (ingestService != null) {
            ingestService.deleteDoc(docId);
        }
        chunkWriter.delete(docId);
        log.info("[knowledge] 已清理文档的索引：docId={}", docId);
    }

    /** 这个文档切出的块（管理面核对用）。 */
    public List<KnowledgePO> chunksOf(String docId) {
        return knowledgeMapper.selectList(
                new LambdaQueryWrapper<KnowledgePO>()
                        .eq(KnowledgePO::getDocId, docId)
                        .orderByAsc(KnowledgePO::getChunkIndex));
    }

    /** 块的标题：优先用章节路径的末级（那一节的名字），没有就用文件名。 */
    private String titleOf(Chunk chunk, KnowledgeDocumentDO document) {
        List<String> path = chunk.metadata().outlinePath();
        if (path != null && !path.isEmpty()) {
            String last = path.get(path.size() - 1);
            if (last != null && !last.isBlank()) {
                return last;
            }
        }
        return document.getDocName() == null ? chunk.index() + "" : document.getDocName();
    }

    /** 章节路径（人读格式）。 */
    private String outlineOf(Chunk chunk) {
        List<String> path = chunk.metadata().outlinePath();
        if (path == null || path.isEmpty()) {
            return "";
        }
        return String.join(OUTLINE_SEPARATOR, path);
    }

    /** 内容哈希（幂等/去重用）。 */
    private static String sha256(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }
}
