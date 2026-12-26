package com.example.mvp.knowledge.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.knowledge.entity.KnowledgeCandidateDO;
import com.example.mvp.knowledge.entity.KnowledgeGapDO;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.knowledge.gap.KnowledgeGapService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 70：<b>知识缺口闭环</b>的管理端接口。
 *
 * <p>闭环：记缺口 → 派生候选 → 复评（批准/驳回）→ 发布到知识库。</p>
 *
 * <p>★ 整个类都标了 {@link RequireAdmin}：发布候选规则 = <b>往知识库写内容</b>，
 * 必须是管理员动作（与 {@code ApprovalController} 同一套兜底：角色判定 + 每次查库）。</p>
 */
@RestController
@RequestMapping("/api/knowledge")
@RequireAdmin
public class KnowledgeGapController {

    private final KnowledgeGapService gapService;

    public KnowledgeGapController(KnowledgeGapService gapService) {
        this.gapService = gapService;
    }

    /** 手动记一条缺口（检索没命中时也会自动记）。 */
    public record GapRequest(String question, String category, String source) {
    }

    @PostMapping("/gaps")
    public Result<Map<String, Object>> recordGap(@RequestBody GapRequest request) {
        Long id = gapService.recordMiss(request.question(), request.category(),
                request.source() == null ? "MANUAL" : request.source(), null, null);
        return Result.success(Map.of("gapId", id));
    }

    @GetMapping("/gaps")
    public Result<List<KnowledgeGapDO>> gaps(@RequestParam(required = false) String status,
                                           @RequestParam(required = false) Integer limit) {
        return Result.success(gapService.listGaps(status, limit == null ? 50 : limit));
    }

    /** 从缺口派生候选规则（待复评）。 */
    public record CandidateRequest(Long gapId, String title, String content, String category) {
    }

    @PostMapping("/candidates")
    public Result<Map<String, Object>> toCandidate(@RequestBody CandidateRequest request) {
        Long id = gapService.toCandidate(request.gapId(), request.title(), request.content(), request.category());
        return Result.success(Map.of("candidateId", id));
    }

    @GetMapping("/candidates")
    public Result<List<KnowledgeCandidateDO>> candidates(@RequestParam(required = false) String status,
                                                         @RequestParam(required = false) Integer limit) {
        return Result.success(gapService.listCandidates(status, limit == null ? 50 : limit));
    }

    @PostMapping("/candidates/{id}/approve")
    public Result<Map<String, Object>> approve(@PathVariable Long id,
                                               @RequestParam(required = false) String reviewer,
                                               @RequestParam(required = false) String note) {
        gapService.approve(id, reviewer, note);
        return Result.success(Map.of("status", "APPROVED"));
    }

    @PostMapping("/candidates/{id}/reject")
    public Result<Map<String, Object>> reject(@PathVariable Long id,
                                              @RequestParam(required = false) String reviewer,
                                              @RequestParam(required = false) String note) {
        gapService.reject(id, reviewer, note);
        return Result.success(Map.of("status", "REJECTED"));
    }

    @PostMapping("/candidates/{id}/publish")
    public Result<Map<String, Object>> publish(@PathVariable Long id) {
        String docId = gapService.publish(id);
        return Result.success(Map.of("docId", docId, "status", "PUBLISHED"));
    }
}
