package com.example.mvp.admin.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.admin.dashboard.DashboardService;
import com.example.mvp.identity.security.RequireAdmin;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 97：<b>管理看板</b>（对齐参考实现的 Dashboard）。
 *
 * <h3>★ 它回答的是「现在怎么样」</h3>
 * <p>agent-mvp 之前只有<b>调用轨迹</b>（{@code cs_turn_trace} / {@code cs_tool_call_trace}）
 * —— 有数据、但<b>没人看</b>：数据躺在表里，要手写 SQL 才看得见。</p>
 *
 * <p>⇒ 这一站把它聚合成看板：KPI、意图分布、工具调用 Top N、工具错误 Top N、按天趋势。
 * <b>不新增任何埋点</b>，只把已有的留痕聚合出来。</p>
 *
 * <h3>★ 为什么全量而不是「只看自己」</h3>
 * <p>「管理看板」的价值在于看<b>整体</b>；只看自己那块没有管理意义
 * ⇒ 聚合绕过用户范围过滤，但端点挂 {@code @RequireAdmin} ⇒ <b>只有管理员能看全量</b>。</p>
 */
@RestController
@RequestMapping("/api/admin/dashboard")
@RequireAdmin
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class DashboardController {

    private final DashboardService service;

    public DashboardController(DashboardService service) {
        this.service = service;
    }

    /** 核心 KPI（含口径与分辨率）。 */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        return Result.success(service.overview());
    }

    /** 意图分布（分类器给出结论的轮次）。 */
    @GetMapping("/intents")
    public Result<List<Map<String, Object>>> intents() {
        return Result.success(service.intents());
    }

    /** 工具调用统计（按工具名）。 */
    @GetMapping("/tools")
    public Result<List<Map<String, Object>>> tools() {
        return Result.success(service.tools());
    }

    /** 工具错误 Top N（★ 站 85 之后 error 列真的有内容了）。 */
    @GetMapping("/tool-errors")
    public Result<List<Map<String, Object>>> toolErrors() {
        return Result.success(service.toolErrors());
    }

    /** 按天趋势（正序，便于画图）。 */
    @GetMapping("/timeline")
    public Result<List<Map<String, Object>>> timeline() {
        return Result.success(service.timeline());
    }
}
