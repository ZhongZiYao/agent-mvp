package com.example.mvp.admin.ops;

import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.agent.intent.IntentRuleService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 106：<b>意图规则</b>的管理端点。
 *
 * <p>★ 全部 {@code @RequireAdmin}：意图规则决定「用户的话归到哪一类」
 * ⇒ 改它等于改整个系统的分流。</p>
 */
@RestController
@RequestMapping("/api/admin/intent-rules")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminIntentRuleController {

    private final IntentRuleService rules;

    public AdminIntentRuleController(IntentRuleService rules) {
        this.rules = rules;
    }

    /** 全部规则。 */
    @GetMapping
    public Result<Map<String, Object>> list() {
        List<Map<String, Object>> rows = rules.list();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("口径", "★ 规则表已可维护，但【尚未接进意图判定链路】⇒ 改这里不会立刻改变对话行为");
        return Result.success(out);
    }

    /** 新建或更新。 */
    @PostMapping
    public Result<Map<String, Object>> save(@RequestBody RuleRequest request,
                                            HttpServletRequest httpRequest) {
        rules.save(request.intent(), request.keywords(), request.category(),
                request.enabled(), AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("intent", request.intent(), "ok", true));
    }

    /** 删除。 */
    @DeleteMapping("/{intent}")
    public Result<Map<String, Object>> delete(@PathVariable String intent,
                                               HttpServletRequest httpRequest) {
        rules.delete(intent, AuthInterceptor.currentUserId(httpRequest));
        return Result.success(Map.of("intent", intent, "ok", true));
    }

    /** 规则请求体。 */
    public record RuleRequest(String intent, String keywords, String category, Boolean enabled) {
    }
}
