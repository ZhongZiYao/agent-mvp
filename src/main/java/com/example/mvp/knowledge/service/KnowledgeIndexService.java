package com.example.mvp.knowledge.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.dao.entity.KnowledgeDocumentDO;
import com.example.mvp.dao.entity.KnowledgePO;
import com.example.mvp.dao.mapper.KnowledgeDocumentMapper;
import com.example.mvp.dao.mapper.KnowledgeMapper;
import com.example.mvp.knowledge.extract.RuleExtractor;
import com.example.mvp.knowledge.parser.DocumentParser;
import com.example.mvp.knowledge.storage.FileStorage;
import com.example.mvp.service.rag.KnowledgeIngestService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 28：<b>把一份上传的文档变成可检索的知识</b>（解析 → 抽规则 → 写库 → 增量索引）。
 *
 * <h3>为什么规则行要落进 {@code cs_knowledge}（而不是只进向量表）</h3>
 * <p>关键词路读的就是 {@code cs_knowledge} ⇒ 文档不落成规则行，
 * 就<b>只有向量路能查到它</b>（检索能力少一半），而且答复里也说不出「来源」。</p>
 *
 * <h3>顺序：先删旧规则，再写新规则，最后增量建索引</h3>
 * <p>★ 规则行的替换写在 {@link KnowledgeRuleWriter} 里（单独一个 Bean）——
 * 同类内部调用不走 Spring 代理 ⇒ {@code @Transactional} 会静默失效。</p>
 */
@Service
public class KnowledgeIndexService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIndexService.class);

    private final KnowledgeDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final FileStorage storage;
    private final DocumentParser parser;
    private final KnowledgeIngestService ingestService;
    private final KnowledgeRuleWriter ruleWriter;

    public KnowledgeIndexService(KnowledgeDocumentMapper documentMapper,
                                KnowledgeMapper knowledgeMapper,
                                FileStorage storage,
                                DocumentParser parser,
                                KnowledgeIngestService ingestService,
                                KnowledgeRuleWriter ruleWriter) {
        this.documentMapper = documentMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.storage = storage;
        this.parser = parser;
        this.ingestService = ingestService;
        this.ruleWriter = ruleWriter;
    }

    /**
     * 索引结果。
     *
     * @param ruleCount  抽出的规则条数
     * @param chunkCount 写进向量表的分块数
     */
    public record IndexResult(int ruleCount, int chunkCount) {
    }

    /**
     * 处理一个文档：取文件 → 解析 → 抽规则 → 写规则 → 增量索引。
     *
     * @param docId           文档 id
     * @param defaultCategory 默认分类（文档里没声明时用）
     * @return 处理结果
     */
    public IndexResult index(String docId, String defaultCategory) {
        KnowledgeDocumentDO document = documentMapper.selectOne(
                new LambdaQueryWrapper<KnowledgeDocumentDO>()
                        .eq(KnowledgeDocumentDO::getDocId, docId));
        if (document == null) {
            throw new IllegalArgumentException("文档不存在：" + docId);
        }

        // ① 取文件 → 解析
        String text;
        try (InputStream content = storage.get(document.getFileUrl())) {
            DocumentParser.ParsedDocument parsed = parser.parse(content, document.getMimeType());
            text = parsed.text();
        } catch (Exception e) {
            throw new IllegalStateException("取文件/解析失败：" + e.getMessage(), e);
        }

        // ② 抽规则行
        List<RuleExtractor.Rule> extracted = RuleExtractor.extract(text, defaultCategory);
        if (extracted.isEmpty()) {
            throw new IllegalStateException("文档里没抽到任何规则（空文件或格式不符）");
        }

        // ③ 写规则行（先删这个文档的旧规则，再插新的 —— 同一事务）
        List<KnowledgePO> rules = new ArrayList<>(extracted.size());
        int index = 0;
        for (RuleExtractor.Rule rule : extracted) {
            KnowledgePO po = new KnowledgePO();
            po.setDocId(docId + "-r" + index++);
            po.setTitle(rule.title());
            po.setContent(rule.content());
            po.setCategory(rule.category());
            po.setSource(document.getDocName());
            rules.add(po);
        }
        ruleWriter.replace(docId, rules);

        // ④ 增量索引（只碰这个文档的分块）
        int chunks = ingestService.ingestDoc(docId, rules);

        log.info("[knowledge] 索引完成：docId={} ⇒ {} 条规则 / {} 个分块", docId, rules.size(), chunks);
        return new IndexResult(rules.size(), chunks);
    }

    /**
     * ★ 站 28：删掉一个文档的【规则行 + 向量分块】。
     *
     * <p>★ 顺序：先删向量分块、再删规则行 —— 反过来的话，
     * 规则行没了但分块还在 ⇒ 召回到的是「已经没有出处」的内容。</p>
     */
    public void deleteDocument(String docId) {
        ingestService.deleteDoc(docId);
        ruleWriter.delete(docId);
        log.info("[knowledge] 已清理文档的索引：docId={}", docId);
    }

    /** 这个文档抽出的规则行（管理面核对用）。 */
    public List<KnowledgePO> rulesOf(String docId) {
        return knowledgeMapper.selectList(
                new LambdaQueryWrapper<KnowledgePO>()
                        .likeRight(KnowledgePO::getDocId, docId + "-")
                        .orderByAsc(KnowledgePO::getDocId));
    }
}
