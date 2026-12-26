package com.example.mvp.admin.ops;

import com.example.mvp.core.common.Result;
import com.example.mvp.core.mapper.TraceAdminMapper;
import com.example.mvp.core.support.RowViews;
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
 * ★ 站 107：<b>链路追踪管理台</b>（跨用户全量）。
 *
 * <p>★ 回答的问题：「<b>这一轮到底发生了什么</b>」——
 * 走了哪个意图、调了哪些工具、失败没有、花了多少。</p>
 */
@RestController
@RequestMapping("/api/admin/traces")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminTraceController {

    private final TraceAdminMapper mapper;

    public AdminTraceController(TraceAdminMapper mapper) {
        this.mapper = mapper;
    }

    /** 运行列表（★ 按会话聚合）。 */
    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(value = "limit", defaultValue = "20") int limit,
                                            @RequestParam(value = "offset", defaultValue = "0") int offset,
                                            @RequestParam(value = "userId", required = false) String userId) {
        int size = limit <= 0 ? 20 : Math.min(limit, 200);
        int from = offset <= 0 ? 0 : offset;
        String key = userId == null || userId.isBlank() ? null : userId.trim();
        List<Map<String, Object>> rows = RowViews.camelizeAll(mapper.pageSessions(size, from, key));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("total", mapper.countSessions(key));
        out.put("limit", size);
        out.put("offset", from);
        out.put("口径", "分母 = 有轨迹记录的【会话数】（按 session 聚合）；"
                + "★ turns = 轮次数；tool_calls / tool_failures = 工具调用与失败次数");
        return Result.success(out);
    }

    /** 某个会话的详情（★ 每一轮 + 工具调用明细）。 */
    @GetMapping("/{sessionId}")
    public Result<Map<String, Object>> detail(@PathVariable String sessionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", sessionId);
        out.put("turns", RowViews.camelizeAll(mapper.turnsOf(sessionId)));
        out.put("toolCalls", RowViews.camelizeAll(mapper.toolCallsOf(sessionId)));
        out.put("口径", "turns = 该会话的每一轮；toolCalls = 这些轮里发生的工具调用（含失败原因）");
        return Result.success(out);
    }
}
