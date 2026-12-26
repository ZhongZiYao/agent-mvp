package com.example.mvp.admin.ops;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.RequireAdmin;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 101：<b>运营视角的对话数据</b>（会话 / 消息 / 对话链路审计）。
 *
 * <h3>★ 为什么这些端点必须挂 {@code @RequireAdmin}</h3>
 * <p>它们<b>绕过了用户范围过滤</b>（管理员要看跨用户的全量）⇒ 权限只能靠角色守住
 * ⇒ <b>绕过过滤 + 没有角色校验 = 任意登录用户能看所有人的聊天记录</b>
 * ⇒ 这两个是<b>必须同时成立</b>的纪律，守卫测试会盯着。</p>
 */
@RestController
@RequestMapping("/api/admin")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminOpsController {

    private final ConversationAdminService conversations;
    private final DialogAuditService dialogAudit;

    public AdminOpsController(ConversationAdminService conversations, DialogAuditService dialogAudit) {
        this.conversations = conversations;
        this.dialogAudit = dialogAudit;
    }

    /** 会话列表（跨用户）。 */
    @GetMapping("/conversations")
    public Result<Map<String, Object>> conversations(@RequestParam(value = "limit", defaultValue = "20") int limit,
                                                    @RequestParam(value = "offset", defaultValue = "0") int offset,
                                                    @RequestParam(value = "keyword", required = false) String keyword) {
        return Result.success(conversations.pageSessions(limit, offset, keyword));
    }

    /** 某个会话的消息（跨用户，正序）。 */
    @GetMapping("/conversations/{sessionId}/messages")
    public Result<Map<String, Object>> messages(@PathVariable String sessionId,
                                                @RequestParam(value = "limit", defaultValue = "50") int limit,
                                                @RequestParam(value = "offset", defaultValue = "0") int offset) {
        return Result.success(conversations.pageMessages(sessionId, limit, offset));
    }

    /** 对话链路审计（跨用户）。 */
    @GetMapping("/audit")
    public Result<Map<String, Object>> audit(@RequestParam(value = "limit", defaultValue = "20") int limit,
                                             @RequestParam(value = "offset", defaultValue = "0") int offset,
                                             @RequestParam(value = "action", required = false) String action,
                                             @RequestParam(value = "keyword", required = false) String keyword) {
        return Result.success(dialogAudit.page(limit, offset, action, keyword));
    }

    /** 已出现过的审计动作类型（给筛选下拉用）。 */
    @GetMapping("/audit/actions")
    public Result<Map<String, Object>> auditActions() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> actions = dialogAudit.actions();
        out.put("actions", actions);
        out.put("口径", "来源 = 对话审计里实际出现过的动作类型（去重后升序）");
        return Result.success(out);
    }
}
