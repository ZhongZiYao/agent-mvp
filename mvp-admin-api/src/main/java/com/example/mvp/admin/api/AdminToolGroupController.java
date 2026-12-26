package com.example.mvp.admin.api;

import com.example.mvp.agent.skill.ToolGroupConfigService;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 113（批次 C）：<b>技能（工具组）管理</b>端点。
 *
 * <h3>★ 为什么必须 ADMIN</h3>
 * <p>技能启停决定<b>模型这一轮能用什么工具</b> ⇒ 关掉退款工具 = 退款问题答不了；
 * 打开不该开的工具 = 模型乱调 ⇒ 都是「改系统行为」级别的操作。</p>
 *
 * <h3>★ 这一页不是「配置存了但不生效」</h3>
 * <p>★ 启停<b>真的接进了工具面</b>：停用的组既不进默认激活、也会被路由结果剔除
 * ⇒ 模型看不到它的 schema、也调不到它（验收要真测行为，不是只看页面能改）。</p>
 */
@RestController
@RequestMapping("/api/admin/tool-groups")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AdminToolGroupController {

    private final ToolGroupConfigService configs;

    public AdminToolGroupController(ToolGroupConfigService configs) {
        this.configs = configs;
    }

    /** 列出全部技能（工具组）。 */
    @GetMapping
    public Result<Map<String, Object>> list() {
        List<Map<String, Object>> rows = configs.listForAdmin();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("口径", "★ 「停用」= 该组工具不再进工具面（模型看不到、也调不到）；"
                + "★ 「默认激活」= 每轮开始时先激活；"
                + "★ 「绑定意图」已落库，但尚未接进路由判定（等批次 D 的意图树）");
        return Result.success(out);
    }

    /** 改一个技能（启停 / 默认激活 / 绑定意图 / 工具清单）。 */
    @PutMapping("/{group}")
    public Result<Map<String, Object>> update(@PathVariable String group,
                                              @RequestBody SkillRequest request,
                                              jakarta.servlet.http.HttpServletRequest httpRequest) {
        configs.save(group, request.label(), request.enabled(), request.defaultActive(),
                request.boundIntents(), request.tools(), AuthInterceptor.currentUserId(httpRequest));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("group", group);
        out.put("enabled", request.enabled());
        out.put("defaultActive", request.defaultActive());
        out.put("口径", "★ 已生效：停用的组不再进工具面（下一轮起）");
        return Result.success(out);
    }

    /** 改技能的请求体。 */
    public record SkillRequest(
            String label,
            Boolean enabled,
            Boolean defaultActive,
            List<String> boundIntents,
            List<String> tools) {
    }
}
