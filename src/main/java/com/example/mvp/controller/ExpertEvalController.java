package com.example.mvp.controller;

import com.example.mvp.common.Result;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.service.EvalBaselineComparator;
import com.example.mvp.service.ExpertDispatchEvalCases;
import com.example.mvp.agent.expert.ExpertCapabilityAuditor;
import com.example.mvp.service.ExpertDispatchMetrics;
import com.example.mvp.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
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
    private final OrderService orderService;
    private final ExpertCapabilityAuditor capabilityAuditor;

    public ExpertEvalController(ExpertDispatchMetrics metrics, OrderService orderService,
                                ExpertCapabilityAuditor capabilityAuditor) {
        this.metrics = metrics;
        this.orderService = orderService;
        this.capabilityAuditor = capabilityAuditor;
    }

    /**
     * ★ 站 79：<b>当前用户的真实订单号</b>（给评测脚本替换问法里的占位符）。
     *
     * <p>★ 为什么需要它：演示订单号带 userId（{@code SO + 日期 + userId 后 6 位 + 序号}）
     * ⇒ 问法里写死订单号<b>永远查不到</b> ⇒ 派单真正的用武之地根本没被覆盖到。</p>
     *
     * <p>⚠️ 只返回【订单号 + 状态】，不返回金额与商品 ⇒ 不新增隐私出口。</p>
     */
    @GetMapping("/dispatch/orders")
    public Result<List<OrderBrief>> orders(HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        List<OrderBrief> out = new java.util.ArrayList<>();
        for (com.example.mvp.dao.entity.OrderPO order
                : orderService.listMyOrders(userId, null, 20)) {
            out.add(new OrderBrief(order.getOrderNo(), order.getStatus()));
        }
        return Result.success(out);
    }

    /** 订单简况（只给评测替换占位符用）。 */
    public record OrderBrief(String orderNo, String status) {
    }

    /**
     * ★ 站 80：派单观测面板（跨会话聚合）。
     *
     * <p>⇒ 派单默认关之后，「有没有人在用、用了多久、失败几次」就只能从这里看。</p>
     */
    @GetMapping("/dispatch/stats")
    public Result<Map<String, Object>> stats() {
        return Result.success(metrics.stats());
    }

    /**
     * ★ 站 87：<b>派单的能力增量审计</b>（为什么派单默认关，以及什么条件下才该开）。
     *
     * <p>⇒ 派单默认关（站 80）的理由<b>不只是</b>「一次 A/B 没看到增益」，
     * 还有一个<b>不依赖噪声的结构性理由</b>：
     * <b>专家能做的每件事，主 Agent 在同一个意图下都能做</b>
     * ⇒ 派单 = 重复已有查询 + 多付一次专家推理。</p>
     */
    @GetMapping("/dispatch/capability")
    public Result<Map<String, Object>> capability() {
        return Result.success(capabilityAuditor.report());
    }

    /**
     * ★ 站 81：<b>与基线对比</b>（评测门禁）。
     *
     * <p>★ 站 84：请求体里的 {@code current} / {@code baseline} 是<b>指标对象</b>
     * （意图评测 = {@code report["metrics"]}，派单评测 = {@code report["metrics"]}），
     * <b>不是整个报告</b> ⇒ 指标路径才能对上
     * ⇒ 传错对象时 {@link EvalBaselineComparator#COMPARABLE_METRIC} 会把它判成失败。</p>
     *
     * @param request 当前指标 + 基线指标（+ 可选的实测噪声表）
     * @return 退化清单（空 = 没退化）
     */
    @PostMapping("/dispatch/baseline-check")
    public Result<Map<String, Object>> baselineCheck(@RequestBody BaselineCheckRequest request) {
        EvalBaselineComparator.NoiseTable noiseTable =
                new EvalBaselineComparator.NoiseTable(request.noise());
        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                request.current(), request.baseline(), noiseTable);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("degraded", comparison.degraded());
        out.put("degradations", comparison.degradations());
        // ★ 站 84：把「到底比了几个」写出来 ——
        //   一个都没比上 ⇒ 门禁直接判失败（上一版这里是「全部跳过 ⇒ 永远通过」）
        out.put("comparedMetrics", comparison.comparedMetrics());
        out.put("unreadableMetrics", comparison.unreadableMetrics());
        out.put("口径一致", comparison.sameScale());
        out.put("currentTurns", comparison.currentTurns());
        out.put("baselineTurns", comparison.baselineTurns());
        // ★ 站 81：把「分辨率」一起给出 —— 30 条用例 ⇒ 一条判错就是 3.3%
        //   ⇒ 任何小于一个用例的差异都不可解释
        int turns = EvalBaselineComparator.turnsOf(comparison.currentTurns());
        out.put("resolution", EvalBaselineComparator.resolution(turns));
        out.put("阈值来源", comparison.thresholdSource());
        out.put("口径", "★ 阈值 = max(实测噪声, 一条用例) × 系数（质量 ×"
                + EvalBaselineComparator.QUALITY_COEFFICIENT
                + "，成本 ×" + EvalBaselineComparator.COST_COEFFICIENT + "）；"
                + "没有实测噪声表的指标回落到内置默认阈值（质量 "
                + EvalBaselineComparator.STRICT_QUALITY_THRESHOLD + " / "
                + EvalBaselineComparator.LOOSE_QUALITY_THRESHOLD + "，成本 "
                + EvalBaselineComparator.COST_THRESHOLD + "）；"
                + "★ 派单率【不比】（派单默认关，波动主要来自开关）；"
                + "★ 误伤率是「越少越好」⇒ 上涨才算退化；"
                + "★ 两边用例数不一致 ⇒ 判失败（口径不同不可比）");
        out.put("★ 怎么读这个门禁", "先看 resolution：它就是「一条用例占多少比例」。"
                + "小于一个用例的差异【不可解释】，不要当成退化。"
                + "再看 comparedMetrics：如果是 0，说明压根没比上（多半是参数传错）。");
        return Result.success(out);
    }

    /**
     * 基线对比请求体。
     *
     * @param current  当前<b>指标对象</b>
     * @param baseline 基线<b>指标对象</b>
     * @param noise    ★ 站 84：实测噪声表（指标路径 → 波动幅度）；给了就用它定阈值
     */
    public record BaselineCheckRequest(Map<String, Object> current, Map<String, Object> baseline,
                                       Map<String, Double> noise) {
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
