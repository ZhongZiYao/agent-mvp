package com.example.mvp.business.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.business.approval.ApprovalItem;
import com.example.mvp.business.approval.ApprovalKind;
import com.example.mvp.business.approval.ApprovalService;
import com.example.mvp.business.approval.ApprovalStatus;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * ★ 站 59：<b>人审侧接口</b>（待审队列 + 批准 / 驳回）。
 *
 * <p><b>整个类都标了 {@link RequireAdmin}</b> ——
 * 「谁能审」这件事必须由<b>接入层</b>统一判定（{@code AuthInterceptor} 每次请求都从库里读角色），
 * 而不是每个接口各写一遍 if。</p>
 *
 * <p>⚠️ <b>这里返回的是别人的申请</b>（跨用户）⇒ 这是全项目<b>唯一</b>允许跨用户读业务数据的地方；
 * 它靠的是「管理员角色 + 每次请求都查库」这两道，而不是靠 DAO 层那层自动过滤
 * （人审队列天然要跨用户 ⇒ 那层过滤在这儿必然失效，只能由这一层的角色判定兜住）。</p>
 */
@RestController
@RequestMapping("/api/approvals")
@RequireAdmin
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    /** 待审队列（跨业务域汇总）。 */
    @GetMapping
    public Result<List<ApprovalItem>> pending(@RequestParam(required = false) Integer limit) {
        return Result.success(approvalService.pending(limit == null ? 50 : limit));
    }

    /**
     * 决定：批准 / 驳回。
     *
     * @param kind 业务域（REFUND / AFTER_SALE）
     * @param id   行主键
     * @param body {@code {"target":"APPROVED","note":"同意退款"}}
     */
    @PostMapping("/{kind}/{id}")
    public Result<ApprovalItem> decide(@PathVariable String kind,
                                       @PathVariable Long id,
                                       @RequestBody DecideRequest body,
                                       HttpServletRequest request) {
        ApprovalKind approvalKind = ApprovalKind.valueOf(kind.toUpperCase());
        ApprovalStatus target = body == null || body.target() == null
                ? ApprovalStatus.APPROVED
                : ApprovalStatus.valueOf(body.target().toUpperCase());
        // ★ 审批人只能取【请求身份】—— 绝不能让请求体自称是谁批的
        String operator = AuthInterceptor.currentUserId(request);
        String note = body == null ? null : body.note();
        return Result.success(approvalService.decide(approvalKind, id, target, operator, note));
    }

    /**
     * 决定请求体。
     *
     * @param target 目标状态（APPROVED / REJECTED）
     * @param note   审批意见 / 驳回理由
     */
    public record DecideRequest(String target, String note) {
    }
}
