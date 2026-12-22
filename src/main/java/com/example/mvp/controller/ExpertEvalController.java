package com.example.mvp.controller;

import com.example.mvp.common.Result;
import com.example.mvp.service.ExpertDispatchEvalCases;
import com.example.mvp.service.ExpertDispatchMetrics;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ★ 站 78：<b>派单触发评测</b>。
 *
 * <p>两个端点：</p>
 * <ul>
 *   <li>{@code GET /api/expert/dispatch/cases} —— 用例清单
 *       （<b>评测集只有一份真相</b>：脚本按它提问，服务按它判分，
 *       两边各写一份必然漂移）；</li>
 *   <li>{@code POST /api/expert/dispatch/eval} —— 传入两组样本，算出
 *       派单率 / 命中率 / 答案增益 / 耗时成本。</li>
 * </ul>
 *
 * <p>⚠️ <b>不标 {@code @RequireAdmin}</b>：评测数据是「自己这批会话」的画像，
 * 而 DAO 层已按 {@code user_id} 过滤（租户拦截器）⇒ 天然是「我的评测」。
 * 评测脚本用普通用户即可跑，不必提权。</p>
 */
@RestController
@RequestMapping("/api/expert")
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ExpertEvalController {

    private final ExpertDispatchMetrics metrics;

    public ExpertEvalController(ExpertDispatchMetrics metrics) {
        this.metrics = metrics;
    }

    /** 评测用例清单。 */
    @GetMapping("/dispatch/cases")
    public Result<List<ExpertDispatchEvalCases.EvalCase>> cases() {
        return Result.success(metrics.cases());
    }

    /**
     * 算派单指标。
     *
     * @param request 两组样本（派单组 / 对照组，同一批用例）
     */
    @PostMapping("/dispatch/eval")
    public Result<Map<String, Object>> eval(@RequestBody EvalRequest request) {
        return Result.success(metrics.evaluate(request.treated(), request.control()));
    }

    /** 请求体。 */
    public record EvalRequest(List<ExpertDispatchMetrics.Sample> treated,
                              List<ExpertDispatchMetrics.Sample> control) {
    }
}
