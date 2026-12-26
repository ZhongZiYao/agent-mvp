package com.example.mvp.agent.api;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import io.agentscope.core.ReActAgent;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * <b>装配快照出口</b> —— 把「这个 Agent 身上到底装了什么」摊开给人看。
 *
 * <p><b>为什么需要这个端点</b>：装配层的错误<b>几乎全部是不报错的静默错误</b>：
 * <ul>
 *   <li>中间件漏挂 → 治理能力在某条路径上失效，没有异常，只是没拦住；</li>
 *   <li>权限规则写错 → 工具该拦没拦 / 不该拦拦了，同样不报错；</li>
 *   <li>{@code maxRetries} 与 {@code modelExecutionConfig} 同时设 → <b>后者赢</b>，
 *       前者被静默丢弃，也不报错。</li>
 * </ul>
 * 唯一的发现手段就是<b>在运行期把装配结果读出来看</b>。
 * 生产级客服系统那边对应的是 admin 的「Agent 配置预览」与诊断链路。</p>
 *
 * <p>用法：{@code GET /api/assembly}</p>
 *
 * <p><b>⚠️ 为什么它不返回 {@code Result} 包装</b>：这是<b>运维诊断端点</b>，
 * 它的响应体本身就是「一份装配快照」——
 * 包一层 {@code Result} 会让运维脚本多写一层取值。
 * <b>业务接口用统一包装，诊断接口直出</b>，这是刻意的区分。</p>
 */
@RestController
public class AgentAssemblyController {

    private final MvpAgentFactory agentFactory;

    public AgentAssemblyController(MvpAgentFactory agentFactory) {
        this.agentFactory = agentFactory;
    }

    /**
     * 展示装配快照。
     *
     * <p><b>★ 站 11 两处修正</b>：</p>
     * <ul>
     *   <li><b>userId 取已鉴权身份</b>（{@link AuthInterceptor#currentUserId}）——
     *       改造前写死 {@code DEMO_USER_ID}，站 9 上了鉴权之后这个快照展示的
     *       「当前用户」是假的；</li>
     *   <li><b>响应包成 {@link Result}</b> —— 本项目其它端点都是
     *       「HTTP 200 + body.code」，前端因此才能用统一的 {@code get()}；
     *       改造前它裸返回 Map，于是前端只能用裸 fetch（不带 token）⇒
     *       站 9 之后必然 401。<b>「能力只接在一条路上」的又一个实例。</b></li>
     * </ul>
     *
     * @param sessionId 会话号（默认用一个演示值）
     */
    @GetMapping("/api/assembly")
    public Result<Map<String, Object>> assembly(@RequestParam(required = false) String sessionId,
                                                HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        String sid = (sessionId == null || sessionId.isBlank())
                ? userId + "-assembly-demo" : sessionId.trim();

        ReActAgent agent = agentFactory.create(userId, sid);
        Map<String, Object> out = new LinkedHashMap<>(agentFactory.describe(agent));
        out.put("userId", userId);
        out.put("sessionId", sid);
        out.put("systemPrompt", agentFactory.systemPrompt());
        return Result.success(out);
    }
}
