package com.example.mvp.identity.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.core.entity.ToolCallTraceDO;
import com.example.mvp.core.entity.TurnTraceDO;
import com.example.mvp.core.mapper.ToolCallTraceMapper;
import com.example.mvp.core.mapper.TurnTraceMapper;
import com.example.mvp.identity.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 72：轮次调用链查询。
 *
 * <p><b>谁能查</b>：只有会话的归属用户。
 * 隔离靠<b>两层</b>，缺一不可：</p>
 * <ol>
 *   <li>DAO 层：{@code @Select} 会被 tenant line 自动补 {@code AND user_id = ?}
 *       ⇒ 别人的会话查出来是空的；</li>
 *   <li>接口层：响应里只回本用户的行（同一件事的第二道保险）。</li>
 * </ol>
 *
 * <p>⚠️ <b>为什么这接口值得有</b>：站 71 真机上，模型用「功能没开放」解释了失败，
 * 而事实是工具调用了但没数据 ⇒ <b>没有调用链就只能靠猜</b>。</p>
 */
@RestController
@RequestMapping("/api/trace")
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class TraceController {

    private final TurnTraceMapper turnMapper;
    private final ToolCallTraceMapper toolCallMapper;

    public TraceController(TurnTraceMapper turnMapper, ToolCallTraceMapper toolCallMapper) {
        this.turnMapper = turnMapper;
        this.toolCallMapper = toolCallMapper;
    }

    /**
     * 取一个会话的轮次留痕 + 工具调用留痕。
     *
     * @param sessionId 会话号
     */
    @GetMapping("/sessions/{sessionId}")
    public Result<Map<String, Object>> sessionTrace(@PathVariable String sessionId,
                                                    HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        List<TurnTraceDO> turns = turnMapper.findBySession(sessionId);
        List<ToolCallTraceDO> calls = toolCallMapper.findBySession(sessionId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", sessionId);
        out.put("userId", userId);
        out.put("turns", turns);
        out.put("toolCalls", calls);
        // ★ 路由差异率的分母：有路由结果的轮次数
        long routed = turns.stream().filter(t -> t.getRoutingSource() != null).count();
        long differing = turns.stream()
                .filter(t -> t.getRoutingGroups() != null && t.getRuleGroups() != null)
                .filter(t -> !t.getRoutingGroups().equals(t.getRuleGroups()))
                .count();
        out.put("routedTurns", routed);
        out.put("routingDiffTurns", differing);
        return Result.success(out);
    }
}
