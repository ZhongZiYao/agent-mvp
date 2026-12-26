package com.example.mvp.admin.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.management.KnowledgeAdminService;
import com.example.mvp.knowledge.management.KnowledgeChunkAdminService;
import com.example.mvp.knowledge.vo.KnowledgeDeleteOutcome;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.example.mvp.identity.security.RequireAdmin;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 28：<b>知识管理面</b>的上传 / 状态 / 重切 / 删除 / 预览。
 *
 * <h3>★ 为什么写侧要 {@code @RequireAdmin}</h3>
 * <p>读侧（{@code search_policy}）对所有登录用户开放；
 * <b>写侧只给管理员</b> —— 否则任何能登录的人都能改掉售后政策，
 * 而模型会把改后的政策当真话说出去（提示注入的放大器）。</p>
 *
 * <h3>★ 这个面在 agent-mvp 里，不另起 admin 应用</h3>
 * <p>理由：写侧与读侧<b>同应用同库</b>（{@code cs_knowledge} 与
 * {@code cs_knowledge_vector} 都在这个 PG 里）⇒ 上传后写块与建索引
 * <b>没有跨库事务问题</b>；另起一个 admin 应用（像生产级客服系统那样）
 * 会把 RAG 的写侧与读侧拆到两个进程，事务边界立刻变复杂。</p>
 */
@RestController
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
@RequestMapping("/api/knowledge")
@RequireAdmin
public class KnowledgeAdminController {

    private final KnowledgeAdminService adminService;

    /**
     * ★ 站 100：块级纠错（★ setter 注入 ⇒ 不动构造参数 ⇒ 既有测试零改动）。
     */
    private KnowledgeChunkAdminService chunkAdminService;

    public KnowledgeAdminController(KnowledgeAdminService adminService) {
        this.adminService = adminService;
    }

    /** ★ 站 100：注入块级纠错服务。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChunkAdminService(KnowledgeChunkAdminService chunkAdminService) {
        this.chunkAdminService = chunkAdminService;
    }

    /**
     * 上传文档。
     *
     * @param file     文件（txt / md / csv / html / pdf / doc / docx / ppt / pptx）
     * @param category 默认分类（★ 站 30：分类是【文档级】的，不再从正文里逐条猜）
     */
    @PostMapping("/documents")
    public Result<KnowledgeDocumentVO> upload(@RequestParam("file") MultipartFile file,
                                              @RequestParam(value = "category", required = false) String category,
                                              HttpServletRequest request) {
        return Result.success(adminService.upload(file, category, currentUser(request)));
    }

    /** 文档列表。 */
    @GetMapping("/documents")
    public Result<List<KnowledgeDocumentVO>> list(@RequestParam(value = "limit", defaultValue = "50") int limit) {
        return Result.success(adminService.list(limit));
    }

    /** 文档详情（状态 / 块数 / 分块数 / 最后一次错误）。 */
    @GetMapping("/documents/{docId}")
    public Result<KnowledgeDocumentVO> get(@PathVariable String docId) {
        return Result.success(adminService.get(docId));
    }

    /**
     * 重新切块（重建索引）。
     *
     * @param mode {@code async}（发 MQ，默认）/ {@code sync}（当前线程当场做）
     */
    @PostMapping("/documents/{docId}/reindex")
    public Result<KnowledgeDocumentVO> reindex(@PathVariable String docId,
                                                @RequestParam(value = "mode", defaultValue = "async") String mode,
                                                HttpServletRequest request) {
        ChunkTaskDispatcher.Mode dispatchMode = "sync".equalsIgnoreCase(mode)
                ? ChunkTaskDispatcher.Mode.SYNC : ChunkTaskDispatcher.Mode.ASYNC;
        return Result.success(adminService.reindex(docId, dispatchMode, currentUser(request)));
    }

    /**
     * 删文档（连带块行、向量分块与原始文件）。
     *
     * <p>★ 站 35：返回 {@link com.example.mvp.knowledge.vo.KnowledgeDeleteOutcome} ——
     * 「DB 删了」与「原文件删了」是<b>两笔账</b>：对象存储不可用时文件会残留，
     * 那个事实必须<b>带回前端</b>，否则管理台显示「已移除」而管理员其实没清干净。</p>
     */
    @DeleteMapping("/documents/{docId}")
    public Result<KnowledgeDeleteOutcome> delete(@PathVariable String docId, HttpServletRequest request) {
        return Result.success(adminService.delete(docId, currentUser(request)));
    }

    /**
     * ★ 站 30：这个文档切出的【块】（管理面核对用）。
     *
     * <p>★ 端点名从 {@code /rules} 改成 {@code /chunks} —— 「规则」这个概念没了
     * （站 29 的「规则行」是按空行猜出来的）。</p>
     */
    @GetMapping("/documents/{docId}/chunks")
    public Result<List<Map<String, Object>>> chunks(@PathVariable String docId) {
        // ★ 站 100：改走块级纠错服务（多带 id / enabled / 字数 ⇒ 前端才能编辑与启停）
        if (chunkAdminService != null) {
            return Result.success(chunkAdminService.listChunks(docId));
        }
        return Result.success(adminService.chunks(docId).stream().map(chunk -> {
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("docId", chunk.getDocId());
            item.put("chunkIndex", chunk.getChunkIndex());
            item.put("title", chunk.getTitle());
            item.put("content", chunk.getContent());
            item.put("category", chunk.getCategory());
            item.put("source", chunk.getSource());
            item.put("outlinePath", chunk.getOutlinePath());
            return item;
        }).toList());
    }

    /**
     * 预览内容（★ 站 31：文本类给原文，富文档给解析后的文本；绝不再返回二进制）。
     *
     * <p>返回 {@code {content, mode, truncated, note}}。</p>
     */
    @GetMapping("/documents/{docId}/preview")
    public Result<Map<String, Object>> preview(@PathVariable String docId) {
        return Result.success(adminService.preview(docId));
    }

    private static String currentUser(HttpServletRequest request) {
        Object value = request.getAttribute("mvp.username");
        return value == null ? "unknown" : String.valueOf(value);
    }

    // ─────────────────── ★ 站 100：块级人工纠错 ───────────────────

    /**
     * ★ 手工新增一个块。
     *
     * <p>运营场景：自动切块把一段政策切碎了 ⇒ 手工补一个块把它接起来。</p>
     */
    @PostMapping("/documents/{docId}/chunks")
    public Result<Map<String, Object>> createChunk(@PathVariable String docId,
                                                    @RequestBody ChunkRequest request,
                                                    HttpServletRequest httpRequest) {
        return Result.success(chunkAdminService().createChunk(docId, request.title(),
                request.content(), request.category(), currentUser(httpRequest)));
    }

    /** ★ 改一个块（正文 / 标题 / 分类）⇒ 同步改向量文本并重建该文档的索引。 */
    @PutMapping("/chunks/{chunkId}")
    public Result<Map<String, Object>> updateChunk(@PathVariable Long chunkId,
                                                    @RequestBody ChunkRequest request,
                                                    HttpServletRequest httpRequest) {
        return Result.success(chunkAdminService().updateChunk(chunkId, request.title(),
                request.content(), request.category(), currentUser(httpRequest)));
    }

    /** ★ 删一个块。 */
    @DeleteMapping("/chunks/{chunkId}")
    public Result<Map<String, Object>> deleteChunk(@PathVariable Long chunkId,
                                                    HttpServletRequest httpRequest) {
        return Result.success(chunkAdminService().deleteChunk(chunkId, currentUser(httpRequest)));
    }

    /**
     * ★ 启用 / 停用一个块。
     *
     * <p>★ 停用不是删除：政策写错了但还没改好时，先停用（立刻不进召回）比删掉安全。</p>
     */
    @PatchMapping("/chunks/{chunkId}/enabled")
    public Result<Map<String, Object>> setChunkEnabled(@PathVariable Long chunkId,
                                                       @RequestParam("value") boolean value,
                                                       HttpServletRequest httpRequest) {
        return Result.success(chunkAdminService().setEnabled(chunkId, value, currentUser(httpRequest)));
    }

    /** ★ 块变更日志（谁在什么时候把哪块改成了什么；★ 保留改前正文可回滚）。 */
    @GetMapping("/documents/{docId}/chunk-logs")
    public Result<Map<String, Object>> chunkLogs(@PathVariable String docId,
                                                  @RequestParam(value = "limit", defaultValue = "20") int limit,
                                                  @RequestParam(value = "offset", defaultValue = "0") int offset) {
        return Result.success(chunkAdminService().chunkLogs(docId, limit, offset));
    }

    // ─────────────────── ★ 站 102：文档级 / 批量 / 搜索 / 档位 ───────────────────

    /**
     * ★ 文档级启停（整篇下架 / 恢复）。
     *
     * <p>★ 口径：文档级启停<b>作用于它的所有块</b> ⇒ 两条召回路同时失效。</p>
     */
    @PatchMapping("/documents/{docId}/enabled")
    public Result<Map<String, Object>> setDocumentEnabled(@PathVariable String docId,
                                                         @RequestParam("value") boolean value,
                                                         HttpServletRequest httpRequest) {
        return Result.success(chunkAdminService().setDocumentEnabled(docId, value, currentUser(httpRequest)));
    }

    /** ★ 块批量启停（逐块记日志与审计）。 */
    @PatchMapping("/chunks/enabled")
    public Result<Map<String, Object>> batchSetChunksEnabled(@RequestBody BatchEnabledRequest request,
                                                             HttpServletRequest httpRequest) {
        return Result.success(chunkAdminService().batchSetChunkEnabled(
                request.chunkIds(), request.value(), currentUser(httpRequest)));
    }

    /** ★ 跨文档搜索（顶栏全局搜索用；只搜启用中的文档）。 */
    @GetMapping("/documents/search")
    public Result<Map<String, Object>> searchDocuments(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return Result.success(chunkAdminService().searchDocuments(keyword, limit));
    }

    /**
     * ★ 摄取档位与切块预算的<b>表单 schema</b>（由后端下发，前端不硬编码）。
     */
    @GetMapping("/ingestion/schema")
    public Result<Map<String, Object>> ingestionSchema() {
        return Result.success(chunkAdminService().ingestionSchema());
    }

    /** 批量启停请求体。 */
    public record BatchEnabledRequest(java.util.List<Long> chunkIds, boolean value) {
    }

    /** 块级服务（未装配时报明确错误，而不是 NPE）。 */
    private KnowledgeChunkAdminService chunkAdminService() {
        if (chunkAdminService == null) {
            throw new IllegalStateException("知识管理面未启用（mvp.knowledge.enabled=false）");
        }
        return chunkAdminService;
    }

    /** 块内容请求体。 */
    public record ChunkRequest(String title, String content, String category) {
    }

}
