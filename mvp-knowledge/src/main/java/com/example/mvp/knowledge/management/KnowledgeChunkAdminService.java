package com.example.mvp.knowledge.management;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.identity.audit.ConfigChangeBizType;
import com.example.mvp.identity.audit.ConfigChangeLogService;
import com.example.mvp.identity.audit.ConfigChangeOperation;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.knowledge.entity.ChunkLogDO;
import com.example.mvp.knowledge.entity.KnowledgeDocumentDO;
import com.example.mvp.knowledge.entity.KnowledgePO;
import com.example.mvp.knowledge.mapper.ChunkLogMapper;
import com.example.mvp.knowledge.mapper.KnowledgeDocumentMapper;
import com.example.mvp.knowledge.mapper.KnowledgeMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.knowledge.retrieval.KnowledgeIngestService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 100：<b>块级人工纠错</b>（改 / 删 / 加 / 启停 / 变更日志）。
 *
 * <h3>★ 为什么必须有它</h3>
 * <p>站 28~30 把知识链路做成了「<b>上传 → 自动切块 → 建索引</b>」的<b>只读产物</b>：
 * 运营发现「这一块抽错了」只能提研发单 ⇒ 知识库在生产上等于不可运营。</p>
 *
 * <h3>★ 五条纪律</h3>
 * <ol>
 *   <li><b>改块必须同步改向量文本</b>：正文改了而 {@code embedding_text} 没改
 *       ⇒ 向量按旧文本、下次重建按新文本 ⇒ 「改了不生效」这类最隐蔽的 bug；</li>
 *   <li><b>停用的块不进召回</b>：向量表没有 {@code enabled} 列
 *       ⇒ 只把启用的块写进向量表（{@code ingestDoc} 的 prune 语义正好清掉停用块的向量），
 *       关键词路则显式过滤；</li>
 *   <li><b>人工改动留痕</b>：块变更日志（可回滚）+ 配置变更审计（带字段级 diff）；</li>
 *   <li><b>没有实质变化就不记审计</b>：点了保存但没改内容 ⇒ 不刷审计；</li>
 *   <li><b>向量路关闭时不失能</b>：{@code ingestService} 可空
 *       ⇒ 只改块行（关键词路照样查得到）⇒ 降级，不是失能。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
public class KnowledgeChunkAdminService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(KnowledgeChunkAdminService.class);

    /** 章节路径与正文之间的分隔（与切块管线一致）。 */
    private static final String CONTEXT_SEPARATOR = "\n";

    private final KnowledgeMapper knowledgeMapper;
    private final KnowledgeDocumentMapper documentMapper;
    private final ChunkLogMapper chunkLogMapper;

    /**
     * ★ 向量路（可选依赖）。
     *
     * <p>★ 向量检索关掉时本 Bean 也要能用（只改块行 ⇒ 关键词路照样查得到）。</p>
     */
    private final KnowledgeIngestService ingestService;

    /** ★ 配置变更审计（setter 注入 ⇒ 不动构造参数）。 */
    private ConfigChangeLogService changeLog;

    /**
     * ★ 站 102：切块预算（★ setter 注入）——
     * 用于把「摄取档位与预算」由后端下发给前端（前端不硬编码这些数）。
     */
    private com.example.mvp.knowledge.chunk.ChunkerProperties chunkerProperties;

    public KnowledgeChunkAdminService(KnowledgeMapper knowledgeMapper,
                                      KnowledgeDocumentMapper documentMapper,
                                      ChunkLogMapper chunkLogMapper,
                                      @Nullable KnowledgeIngestService ingestService) {
        this.knowledgeMapper = knowledgeMapper;
        this.documentMapper = documentMapper;
        this.chunkLogMapper = chunkLogMapper;
        this.ingestService = ingestService;
    }

    /** ★ 注入配置变更审计（可选）。 */
    @Autowired(required = false)
    public void setChangeLog(ConfigChangeLogService changeLog) {
        this.changeLog = changeLog;
    }

    /** ★ 站 102：注入切块预算（用于下发摄取档位 schema）。 */
    @Autowired(required = false)
    public void setChunkerProperties(com.example.mvp.knowledge.chunk.ChunkerProperties chunkerProperties) {
        this.chunkerProperties = chunkerProperties;
    }

    // ─────────────────────────── 读 ───────────────────────────

    /** 某个文档的块列表（含停用的）。 */
    public List<Map<String, Object>> listChunks(String docId) {
        List<KnowledgePO> blocks = knowledgeMapper.selectList(new LambdaQueryWrapper<KnowledgePO>()
                .eq(KnowledgePO::getDocId, docId)
                .orderByAsc(KnowledgePO::getChunkIndex));
        List<Map<String, Object>> out = new ArrayList<>(blocks.size());
        for (KnowledgePO block : blocks) {
            out.add(toView(block));
        }
        return out;
    }

    /** 块变更日志（分页）。 */
    public Map<String, Object> chunkLogs(String docId, int limit, int offset) {
        int size = limit <= 0 ? 20 : Math.min(limit, 200);
        int from = offset <= 0 ? 0 : offset;
        List<ChunkLogDO> rows = chunkLogMapper.pageByDoc(docId, size, from);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (ChunkLogDO row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("docId", row.getDocId());
            item.put("chunkId", row.getChunkId());
            item.put("chunkIndex", row.getChunkIndex());
            item.put("operation", row.getOperation());
            item.put("operator", row.getOperator());
            item.put("title", row.getTitle());
            item.put("beforeContent", row.getBeforeContent());
            item.put("afterContent", row.getAfterContent());
            item.put("summary", row.getSummary());
            item.put("createTime", row.getCreateTime());
            out.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", out);
        result.put("total", chunkLogMapper.countByDoc(docId));
        result.put("limit", size);
        result.put("offset", from);
        result.put("口径", "分母 = 该文档的块变更总条数；★ 保留改动前正文 ⇒ 改错了能退回去");
        return result;
    }

    // ─────────────────────────── 写 ───────────────────────────

    /**
     * ★ 改一个块（正文 / 标题 / 分类）。
     *
     * @return 改完之后的块视图
     */
    public Map<String, Object> updateChunk(Long chunkId, String title, String content,
                                           String category, String operator) {
        KnowledgePO block = requireChunk(chunkId);
        Map<String, Object> before = snapshot(block);

        String newContent = content == null ? block.getContent() : content;
        if (newContent == null || newContent.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "块内容不能为空");
        }
        block.setTitle(title == null ? block.getTitle() : title.trim());
        block.setContent(newContent);
        if (category != null) {
            block.setCategory(category.trim());
        }
        // ★ 纪律①：正文改了 ⇒ 向量文本必须同步改（否则「改了不生效」）
        block.setEmbeddingText(composeEmbeddingText(block.getOutlinePath(), newContent));
        block.setContentHash(sha256(newContent));
        knowledgeMapper.updateById(block);

        // ★ 纪律②：重新索引（只写启用的块 ⇒ 停用的块自动被清掉向量）
        reindex(block.getDocId());

        Map<String, Object> after = snapshot(block);
        writeLog(block, ConfigChangeOperation.UPDATE, asText(before.get("content")), newContent,
                "改块：" + (block.getTitle() == null ? "" : block.getTitle()), operator);
        recordAudit(operator, ConfigChangeOperation.UPDATE, block, before, after,
                "改块：" + (block.getTitle() == null ? "" : block.getTitle()));
        return toView(block);
    }

    /**
     * ★ 删一个块。
     *
     * <p>⚠️ <b>不重排块序号</b>：重排会改掉其它块的 {@code id}
     * ⇒ 前端缓存的块 id 全部失效、块日志里的 chunkId 也对不上
     * ⇒ 留一个序号空洞（顺序仍正确）比连锁失效便宜。</p>
     */
    public Map<String, Object> deleteChunk(Long chunkId, String operator) {
        KnowledgePO block = requireChunk(chunkId);
        Map<String, Object> before = snapshot(block);
        knowledgeMapper.deleteById(chunkId);

        // ★ prune 语义会把「不在本次集合里」的分块删掉 ⇒ 被删块的向量同时消失
        reindex(block.getDocId());

        writeLog(block, ConfigChangeOperation.DELETE, String.valueOf(before.get("content")), null,
                "删块：" + (block.getTitle() == null ? "" : block.getTitle()), operator);
        recordAudit(operator, ConfigChangeOperation.DELETE, block, before, null,
                "删块：" + (block.getTitle() == null ? "" : block.getTitle()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("docId", block.getDocId());
        out.put("chunkIndex", block.getChunkIndex());
        return out;
    }

    /**
     * ★ 手工加一个块（接在该文档最后一块之后）。
     */
    public Map<String, Object> createChunk(String docId, String title, String content,
                                           String category, String operator) {
        if (content == null || content.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "块内容不能为空");
        }
        KnowledgeDocumentDO document = documentMapper.selectOne(
                new LambdaQueryWrapper<KnowledgeDocumentDO>().eq(KnowledgeDocumentDO::getDocId, docId));
        if (document == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "文档不存在：" + docId);
        }
        KnowledgePO block = new KnowledgePO();
        block.setDocId(docId);
        block.setChunkIndex(knowledgeMapper.selectMaxChunkIndex(docId) + 1);
        block.setTitle(title == null || title.isBlank() ? null : title.trim());
        block.setContent(content);
        block.setCategory(category == null || category.isBlank() ? null : category.trim());
        block.setSource(document.getDocName());
        block.setOutlinePath("");
        block.setEmbeddingText(composeEmbeddingText("", content));
        block.setContentHash(sha256(content));
        block.setEnabled(1);
        knowledgeMapper.insert(block);

        reindex(docId);

        Map<String, Object> after = snapshot(block);
        writeLog(block, ConfigChangeOperation.CREATE, null, content,
                "新增块：" + (block.getTitle() == null ? "" : block.getTitle()), operator);
        recordAudit(operator, ConfigChangeOperation.CREATE, block, null, after,
                "新增块：" + (block.getTitle() == null ? "" : block.getTitle()));
        return toView(block);
    }

    /**
     * ★ 启用 / 停用一个块。
     *
     * <p>★ 停用不是删除：政策写错了但还没改好时，先停用（立刻不进召回）比删掉安全。</p>
     */
    public Map<String, Object> setEnabled(Long chunkId, boolean enabled, String operator) {
        KnowledgePO block = requireChunk(chunkId);
        int target = enabled ? 1 : 0;
        if (block.getEnabled() == target) {
            // ★ 没有实质变化 ⇒ 不重写、不记审计
            return toView(block);
        }
        Map<String, Object> before = snapshot(block);
        block.setEnabled(target);
        knowledgeMapper.updateById(block);

        // ★ 停用 ⇒ 该块不再写进向量表 ⇒ prune 会把它的向量清掉；启用 ⇒ 写回来
        reindex(block.getDocId());

        Map<String, Object> after = snapshot(block);
        ConfigChangeOperation operation = enabled ? ConfigChangeOperation.ENABLE : ConfigChangeOperation.DISABLE;
        writeLog(block, operation, String.valueOf(before.get("enabled")), String.valueOf(target),
                (enabled ? "启用块：" : "停用块：") + (block.getTitle() == null ? "" : block.getTitle()), operator);
        recordAudit(operator, operation, block, before, after,
                (enabled ? "启用块：" : "停用块：") + (block.getTitle() == null ? "" : block.getTitle()));
        return toView(block);
    }

    // ─────────────────────────── 站 102：文档级与批量 ───────────────────────────

    /**
     * ★ 站 102：<b>文档级启停</b>（整篇下架 / 恢复）。
     *
     * <p>★ 口径：<b>文档级启停作用于它的所有块</b> ⇒
     * 停用时该文档的块全部停用 + 从向量表清掉 ⇒ <b>两条召回路同时失效</b>；
     * 启用时块全部恢复 + 重建向量。</p>
     */
    public Map<String, Object> setDocumentEnabled(String docId, boolean enabled, String operator) {
        KnowledgeDocumentDO document = documentMapper.selectOne(
                new LambdaQueryWrapper<KnowledgeDocumentDO>().eq(KnowledgeDocumentDO::getDocId, docId));
        if (document == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "文档不存在：" + docId);
        }
        int target = enabled ? 1 : 0;
        documentMapper.updateEnabled(docId, target);
        knowledgeMapper.setEnabledForDoc(docId, target);

        // ★ 向量路：停用 ⇒ 把这个文档的向量分块全删；启用 ⇒ 只写启用的块
        if (ingestService != null) {
            if (enabled) {
                ingestService.ingestDoc(docId, knowledgeMapper.selectEnabledBlocks(docId));
            } else {
                ingestService.deleteDoc(docId);
            }
        }

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("enabled", enabled ? 0 : 1);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("enabled", target);
        if (changeLog != null) {
            changeLog.recordWithDiff(operator, ConfigChangeBizType.KNOWLEDGE,
                    enabled ? ConfigChangeOperation.ENABLE : ConfigChangeOperation.DISABLE,
                    "knowledge_document", docId,
                    (enabled ? "启用文档：" : "停用文档：") + document.getDocName(),
                    "★ 文档级启停作用于它的所有块（两条召回路同时生效）", before, after);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("docId", docId);
        out.put("enabled", target);
        out.put("口径", "文档级启停【作用于该文档的所有块】；★ 文档被停用前就停用的块，会在恢复后一起启用");
        return out;
    }

    /**
     * ★ 站 102：<b>块批量启停</b>。
     *
     * <p>★ 逐块写日志与审计（口径与单个操作一致：一次操作 = 一个对象）。</p>
     */
    public Map<String, Object> batchSetChunkEnabled(List<Long> chunkIds, boolean enabled, String operator) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "请先勾选要操作的块");
        }
        int target = enabled ? 1 : 0;
        int affected = knowledgeMapper.setEnabledForChunks(chunkIds, target);

        // ★ 受影响的文档要重算向量（停用的块不该留在向量表里）
        java.util.Set<String> touchedDocs = new java.util.LinkedHashSet<>();
        for (Long chunkId : chunkIds) {
            KnowledgePO block = knowledgeMapper.selectById(chunkId);
            if (block == null) {
                continue;
            }
            touchedDocs.add(block.getDocId());
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("enabled", enabled ? 0 : 1);
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("enabled", target);
            writeLog(block, enabled ? ConfigChangeOperation.ENABLE : ConfigChangeOperation.DISABLE,
                    String.valueOf(enabled ? 0 : 1), String.valueOf(target),
                    (enabled ? "启用块：" : "停用块：") + (block.getTitle() == null ? "" : block.getTitle()),
                    operator);
            if (changeLog != null) {
                changeLog.recordWithDiff(operator, ConfigChangeBizType.KNOWLEDGE_CHUNK,
                        enabled ? ConfigChangeOperation.ENABLE : ConfigChangeOperation.DISABLE,
                        "knowledge_chunk", String.valueOf(chunkId),
                        (enabled ? "启用块：" : "停用块：") + (block.getTitle() == null ? "" : block.getTitle()),
                        "★ 批量启停", before, after);
            }
        }
        if (ingestService != null) {
            for (String docId : touchedDocs) {
                ingestService.ingestDoc(docId, knowledgeMapper.selectEnabledBlocks(docId));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("affected", affected);
        out.put("touchedDocs", touchedDocs.size());
        out.put("口径", "affected = 实际改动的块数；★ 逐块记日志与审计（一次操作 = 一个对象）");
        return out;
    }

    /**
     * ★ 站 102：<b>跨文档搜索</b>（顶栏全局搜索）。
     *
     * <p>★ 只搜启用中的文档（停用的不该被搜出来）。</p>
     */
    public Map<String, Object> searchDocuments(String keyword, int limit) {
        int size = limit <= 0 ? 20 : Math.min(limit, 100);
        String key = keyword == null || keyword.isBlank() ? null : keyword.trim();
        List<Map<String, Object>> rows = documentMapper.adminSearch(key, size);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows.stream()
                .map(com.example.mvp.core.support.RowViews::camelize)
                .toList());
        out.put("limit", size);
        out.put("口径", "只搜【启用中】的文档；按文档名 / 文档 id 模糊匹配");
        return out;
    }

    /**
     * ★ 站 102：<b>摄取档位由后端下发表单 schema</b>。
     *
     * <p>★ 为什么不让前端硬编码：加一种解析档位或调切块预算时，
     * <b>后端改一处、前端自动跟随</b>；两边各写一份就会漂移。</p>
     */
    public Map<String, Object> ingestionSchema() {
        List<Map<String, Object>> options = new ArrayList<>();
        for (com.example.mvp.knowledge.parser.registry.ParseProfile profile
                : com.example.mvp.knowledge.parser.registry.ParseProfile.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", profile.getCode());
            item.put("label", "fast".equals(profile.getCode()) ? "快速档" : "保真档");
            item.put("hint", "fast".equals(profile.getCode())
                    ? "能结构化就结构化，不追求版面还原（快、便宜）"
                    : "复杂版面走版面解析（慢、贵，但版面还原更好）");
            options.add(item);
        }
        List<Map<String, Object>> budgetFields = new ArrayList<>();
        com.example.mvp.knowledge.chunk.model.ChunkBudget budget = chunkerProperties == null
                ? new com.example.mvp.knowledge.chunk.model.ChunkBudget(
                        com.example.mvp.knowledge.chunk.model.ChunkBudget.DEFAULT_MAX_CHARS,
                        com.example.mvp.knowledge.chunk.model.ChunkBudget.defaultOverlapFor(
                                com.example.mvp.knowledge.chunk.model.ChunkBudget.DEFAULT_MAX_CHARS),
                        com.example.mvp.knowledge.chunk.model.ChunkBudget.DEFAULT_ROWS_PER_CHUNK)
                : chunkerProperties.resolvedBudget();
        budgetFields.add(field("maxChars", "块目标大小（字符）", budget.maxChars(), 256, 8192));
        budgetFields.add(field("overlapChars", "块重叠（字符）", budget.overlapChars(), 0, 1024));
        budgetFields.add(field("rowsPerChunk", "每块行数", budget.rowsPerChunk(), 1, 1000));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("parseProfileLabel", "解析档位");
        out.put("options", options);
        out.put("budgetFields", budgetFields);
        out.put("口径", "★ 档位与预算由后端下发（前端不硬编码）；默认值取当前配置");
        return out;
    }

    /** 一个预算字段的表单描述。 */
    private static Map<String, Object> field(String key, String label, int defaultValue, int min, int max) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("defaultValue", defaultValue);
        item.put("min", min);
        item.put("max", max);
        return item;
    }

    // ─────────────────────────── 内部 ───────────────────────────

    /** 取块（不存在 ⇒ 明确报错）。 */
    private KnowledgePO requireChunk(Long chunkId) {
        KnowledgePO block = knowledgeMapper.selectById(chunkId);
        if (block == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "块不存在：" + chunkId);
        }
        return block;
    }

    /**
     * ★ 重新索引这个文档的块（只写启用的块）。
     *
     * <p>⚠️ 向量路关闭时只记一条 WARN：块行仍然改了 ⇒ 关键词路照样查得到
     * ⇒ <b>降级，不是失能</b>。</p>
     */
    private void reindex(String docId) {
        if (ingestService == null) {
            log.warn("[knowledge] 向量检索已关闭 ⇒ 只改块行，关键词路可用：docId={}", docId);
            return;
        }
        List<KnowledgePO> enabled = knowledgeMapper.selectEnabledBlocks(docId);
        ingestService.ingestDoc(docId, enabled);
    }

    /**
     * ★ 向量文本：<b>章节路径 + 正文</b>。
     *
     * <p>⚠️ 与自动切块的口径<b>刻意不同</b>：自动切块拼的是「正文尚未覆盖的那段路径」
     * （因为正文自带标题）；人工编辑时正文可能被整段替换
     * ⇒ 这里带上<b>整条路径</b>（保守：宁可多带上下文，也不要丢章节信息）。</p>
     */
    static String composeEmbeddingText(String outlinePath, String content) {
        if (outlinePath == null || outlinePath.isBlank()) {
            return content;
        }
        return outlinePath.strip() + CONTEXT_SEPARATOR + content;
    }

    /** 内容哈希（口径与切块管线一致：SHA-256 的十六进制）。 */
    static String sha256(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }

    /** 块 ⇒ 给人看的视图。 */
    private static Map<String, Object> toView(KnowledgePO block) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", block.getId());
        item.put("docId", block.getDocId());
        item.put("chunkIndex", block.getChunkIndex());
        item.put("title", block.getTitle());
        item.put("content", block.getContent());
        item.put("category", block.getCategory());
        item.put("source", block.getSource());
        item.put("outlinePath", block.getOutlinePath());
        item.put("contentHash", block.getContentHash());
        item.put("enabled", block.getEnabled());
        item.put("charCount", block.getContent() == null ? 0 : block.getContent().length());
        item.put("updateTime", block.getUpdateTime());
        return item;
    }

    /** 快照里的值 ⇒ 文本（null 保持 null，不变成字符串 "null"）。 */
    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** 块 ⇒ 审计快照（只取「会被审计的字段」，避免把整篇正文塞进快照列）。 */
    private static Map<String, Object> snapshot(KnowledgePO block) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("title", block.getTitle());
        item.put("content", block.getContent());
        item.put("category", block.getCategory());
        item.put("enabled", block.getEnabled());
        item.put("chunkIndex", block.getChunkIndex());
        return item;
    }

    /** 写一条块变更日志。 */
    private void writeLog(KnowledgePO block, ConfigChangeOperation operation,
                          String beforeContent, String afterContent, String summary, String operator) {
        try {
            ChunkLogDO row = new ChunkLogDO();
            row.setDocId(block.getDocId());
            row.setChunkId(block.getId());
            row.setChunkIndex(block.getChunkIndex());
            row.setOperation(operation.name());
            row.setOperator(operator == null || operator.isBlank() ? "unknown" : operator);
            row.setTitle(block.getTitle());
            row.setBeforeContent(beforeContent);
            row.setAfterContent(afterContent);
            row.setBeforeHash(beforeContent == null ? null : sha256(beforeContent));
            row.setAfterHash(afterContent == null ? null : sha256(afterContent));
            row.setSummary(summary);
            chunkLogMapper.insertLog(row);
        } catch (Exception e) {
            // ★ 日志写失败不许影响主流程（块已经改了，不能因为日志失败而回滚业务）
            log.warn("[knowledge] 块变更日志写入失败（不影响主流程）：{}", e.toString());
        }
    }

    /** 记一条带字段级差异的审计。 */
    private void recordAudit(String operator, ConfigChangeOperation operation, KnowledgePO block,
                             Map<String, Object> before, Map<String, Object> after, String summary) {
        if (changeLog == null) {
            return;
        }
        changeLog.recordWithDiff(operator, ConfigChangeBizType.KNOWLEDGE_CHUNK, operation,
                "knowledge_chunk", String.valueOf(block.getId()), summary,
                "块序号 " + block.getChunkIndex() + "；★ 字段级差异见 change_diff", before, after);
    }
}
