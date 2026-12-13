package com.example.mvp.knowledge.controller;

import com.example.mvp.common.Result;
import com.example.mvp.knowledge.mq.ChunkTaskDispatcher;
import com.example.mvp.knowledge.service.KnowledgeAdminService;
import com.example.mvp.knowledge.vo.KnowledgeDeleteOutcome;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.example.mvp.security.RequireAdmin;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
 * <b>没有跨库事务问题</b>；另起一个 admin 应用（像 customer_work 那样）
 * 会把 RAG 的写侧与读侧拆到两个进程，事务边界立刻变复杂。</p>
 */
@RestController
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
@RequestMapping("/api/knowledge")
@RequireAdmin
public class KnowledgeAdminController {

    private final KnowledgeAdminService adminService;

    public KnowledgeAdminController(KnowledgeAdminService adminService) {
        this.adminService = adminService;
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
}
