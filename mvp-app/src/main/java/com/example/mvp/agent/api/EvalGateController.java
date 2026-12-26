package com.example.mvp.agent.api;

import com.example.mvp.core.common.Result;
import com.example.mvp.agent.intent.EvalBaselineComparator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ★ 站 96：<b>评测门禁的对比端点</b>（★ 从原「派单评测」控制器里搬出来）。
 *
 * <h3>★ 为什么搬家</h3>
 * <p>站 96 回滚了「专家派单 / 派单工具」那条线，而本端点原本住在
 * {@code ExpertEvalController}（那是为了评测派单而建的）⇒ 跟着被删了。
 * 但<b>门禁本身与派单无关</b>（它比较的是任意两组指标）
 * ⇒ 它是站 84 的成果，<b>不该被回滚带走</b> ⇒ 搬到本控制器，
 * 并把 URL 从 {@code /api/expert/dispatch/baseline-check}
 * 改成 {@code /api/eval/baseline-check}（★ 原路径里的「dispatch」是派单的痕迹，
 * 现在会误导人）。
 *
 * <h3>本端点的三条 fail-closed 设计（站 84/85 立的规矩）</h3>
 * <ol>
 *   <li><b>一个指标都没比上</b> ⇒ 判失败（防止「读不到指标 ⇒ 静默通过」）；</li>
 *   <li><b>两边口径（轮次数）不一致</b> ⇒ 判失败；</li>
 *   <li><b>两边形状不一致</b>（只有一个指标只有一边有）⇒ 判失败。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class EvalGateController {

    /**
     * ★ 与基线对比（评测门禁）。
     *
     * @param request 当前指标 + 基线指标（+ 可选的实测噪声表）
     * @return 退化清单（空 = 没退化）
     */
    @PostMapping("/baseline-check")
    public Result<Map<String, Object>> baselineCheck(@RequestBody BaselineCheckRequest request) {
        EvalBaselineComparator.NoiseTable noiseTable =
                new EvalBaselineComparator.NoiseTable(request.noise());
        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                request.current(), request.baseline(), noiseTable);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("degraded", comparison.degraded());
        out.put("degradations", comparison.degradations());
        // ★ 站 84：把「到底比了几个」写出来 —— 一个都没比上 ⇒ 门禁必须失败
        out.put("comparedMetrics", comparison.comparedMetrics());
        out.put("unreadableMetrics", comparison.unreadableMetrics());
        out.put("口径一致", comparison.sameScale());
        out.put("currentTurns", comparison.currentTurns());
        out.put("baselineTurns", comparison.baselineTurns());
        // ★ 站 81：把「分辨率」一起给出 —— 30 条用例 ⇒ 一条判错就是 3.3%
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
}
