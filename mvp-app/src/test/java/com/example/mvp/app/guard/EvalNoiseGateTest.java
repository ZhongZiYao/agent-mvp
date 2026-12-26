package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.intent.EvalBaselineComparator;
import com.example.mvp.core.persistence.UserScopeLineHandler;

/**
 * ★ 站 84：<b>「阈值由实测噪声驱动」的评测门禁</b>。
 *
 * <h3>这一站的测试在钉什么</h3>
 * <p>站 84 的主题不是「新增一个阈值」，而是<b>修掉三个「门禁自己坏了」的坑</b>
 * —— 每一个都是「看起来在把关、实际上永远放行」或「方向反了」：</p>
 * <ol>
 *   <li><b>门禁不能因为「读不到指标」而永远通过</b>
 *       （上一版：意图指标路径对不上 ⇒ 全部跳过 ⇒ 永远报「没退化」）；</li>
 *   <li><b>误伤率方向不能反</b>（越低越好 ⇒ 上涨才是退化）；</li>
 *   <li><b>口径不一致必须拒比</b>（14 条基线 vs 30 条当前 ⇒ 差全是假的）。</li>
 * </ol>
 */
class EvalNoiseGateTest {

    /** 意图评测的指标对象（形状 = report["metrics"]）。 */
    private static Map<String, Object> intentMetrics(int turns, double accuracy,
                                                     double classifiedCoverage, double ruleCoverage,
                                                     double misfireRate, double worseThanRuleRate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("turns", turns);
        m.put("classificationAccuracy", accuracy);
        m.put("classifiedCoverage", classifiedCoverage);
        m.put("ruleCoverage", ruleCoverage);
        m.put("misfireRate", misfireRate);
        m.put("worseThanRuleRate", worseThanRuleRate);
        return m;
    }

    /** 派单评测的指标对象（形状 = report["metrics"]）。 */
    private static Map<String, Object> dispatchMetrics(int turns, double rubric,
                                                       double answer, double costMs) {
        Map<String, Object> treated = new LinkedHashMap<>();
        treated.put("turns", turns);
        treated.put("rubricPassRate", rubric);
        treated.put("answerRate", answer);
        treated.put("avgCostMs", costMs);
        Map<String, Object> control = new LinkedHashMap<>();
        control.put("turns", turns);
        control.put("rubricPassRate", rubric);
        control.put("answerRate", answer);
        control.put("avgCostMs", costMs);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("treated", treated);
        root.put("control", control);
        return root;
    }

    private static Map<String, Double> noiseMap(String key, double value) {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static boolean hasMetric(EvalBaselineComparator.Comparison comparison, String metric) {
        return comparison.degradations().stream().anyMatch(d -> d.metric().equals(metric));
    }

    @Test
    @DisplayName("★ 站84-01：★ 意图指标真的参与了比较（上一版全是 no-op）")
    void intentMetricsAreActuallyCompared() {
        Map<String, Object> baseline = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);
        Map<String, Object> current = intentMetrics(30, 0.9, 0.9333, 0.9, 0.0333, 0.1);

        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(Map.of()));

        assertEquals(5, comparison.comparedMetrics(),
                "★ 5 个意图指标都该被比上；读不到说明路径与参数形状对不上");
        assertTrue(comparison.comparedMetrics() > 0, "★ 一个都没比上 ⇒ 门禁等于没挂");
    }

    @Test
    @DisplayName("★ 站84-02：★ 误伤率【上涨】才算退化（方向不能反）")
    void misfireRateIncreaseIsDegradation() {
        Map<String, Object> baseline = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);
        Map<String, Object> current = intentMetrics(30, 0.9, 0.8667, 0.9, 0.1333, 0.1);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("misfireRate", 0.0334));

        EvalBaselineComparator.Comparison comparison =
                EvalBaselineComparator.compareDetailed(current, baseline, noise);

        assertTrue(hasMetric(comparison, "misfireRate"),
                "★ 误伤率从 0.0333 涨到 0.1333（4 条用例）⇒ 必须报退化：" + comparison.degradations());
    }

    @Test
    @DisplayName("★ 站84-03：★ 误伤率【下降】是好事 ⇒ 绝不能判退化（旧代码正好判反）")
    void misfireRateDecreaseIsNotDegradation() {
        Map<String, Object> baseline = intentMetrics(30, 0.9, 0.8667, 0.9, 0.1333, 0.1);
        Map<String, Object> current = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("misfireRate", 0.0334));

        EvalBaselineComparator.Comparison comparison =
                EvalBaselineComparator.compareDetailed(current, baseline, noise);

        assertFalse(hasMetric(comparison, "misfireRate"),
                "★ 误伤率下降是改善，旧代码把它判成退化（方向反了）：" + comparison.degradations());
        assertTrue(comparison.degradations().isEmpty(),
                "★ 这一轮应当一条退化都没有：" + comparison.degradations());
    }

    @Test
    @DisplayName("★ 站84-04：★ 噪声表驱动阈值（内置默认 0.25 ⇒ 不报；实测噪声 0.02 ⇒ 报）")
    void noiseTableDrivesThreshold() {
        Map<String, Object> baseline = dispatchMetrics(100, 0.75, 0.92, 10000d);
        Map<String, Object> current = dispatchMetrics(100, 0.70, 0.92, 10000d);

        // 没有噪声表 ⇒ 用内置默认阈值 0.25 ⇒ 0.70 只掉 0.05，不算退化
        EvalBaselineComparator.Comparison withoutNoise = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(Map.of()));
        assertFalse(hasMetric(withoutNoise, "treated.rubricPassRate"),
                "★ 内置阈值下不该报：" + withoutNoise.degradations());

        // 给了实测噪声 0.02 ⇒ 阈值收紧到 0.02 ⇒ 0.05 > 0.02 ⇒ 报
        EvalBaselineComparator.Comparison withNoise = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(
                        noiseMap("treated.rubricPassRate", 0.02)));
        assertTrue(hasMetric(withNoise, "treated.rubricPassRate"),
                "★ 噪声表给了 0.02 ⇒ 阈值就该是 0.02：" + withNoise.degradations());
    }

    @Test
    @DisplayName("★ 站84-05：★ 噪声表里没有该指标 ⇒ 回落到内置默认阈值")
    void missingNoiseFallsBackToDefault() {
        Map<String, Object> baseline = dispatchMetrics(12, 0.75, 0.92, 10000d);
        Map<String, Object> current = dispatchMetrics(12, 0.30, 0.92, 10000d);
        // 噪声表里只有别的指标 ⇒ rubric 走默认阈值 0.25 ⇒ 0.30 < 0.50 ⇒ 报
        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(
                        noiseMap("classificationAccuracy", 0.0)));

        assertTrue(hasMetric(comparison, "treated.rubricPassRate"),
                "★ 没有实测噪声就该回落到内置阈值并照常把关：" + comparison.degradations());
    }

    @Test
    @DisplayName("★ 站84-06：★ 成本指标用 1.5 倍系数（11200/10000 = +12% < 15% ⇒ 不报）")
    void costUsesCoefficient() {
        Map<String, Object> baseline = dispatchMetrics(12, 0.75, 0.92, 10000d);
        Map<String, Object> current = dispatchMetrics(12, 0.75, 0.92, 11200d);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("treated.avgCostMs", 0.10));

        EvalBaselineComparator.Comparison comparison =
                EvalBaselineComparator.compareDetailed(current, baseline, noise);

        assertFalse(hasMetric(comparison, "treated.avgCostMs"),
                "★ 成本阈值 = 噪声 ×1.5 = 15% ⇒ +12% 不算退化：" + comparison.degradations());
    }

    @Test
    @DisplayName("★ 站84-07：★ 成本涨过阈值 ⇒ 照报（确认成本路径本身是通的）")
    void costIncreaseIsStillDetected() {
        Map<String, Object> baseline = dispatchMetrics(12, 0.75, 0.92, 10000d);
        Map<String, Object> current = dispatchMetrics(12, 0.75, 0.92, 12000d);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("treated.avgCostMs", 0.10));

        EvalBaselineComparator.Comparison comparison =
                EvalBaselineComparator.compareDetailed(current, baseline, noise);

        assertTrue(hasMetric(comparison, "treated.avgCostMs"),
                "★ +20% > 15% ⇒ 该报：" + comparison.degradations());
    }

    @Test
    @DisplayName("★ 站84-08：★ 阈值不得低于「一条用例」（噪声实测为 0 的指标也不能被抖动误报）")
    void thresholdNeverBelowOneCase() {
        // 分类准确率实测噪声 = 0（连跑两遍完全一致）⇒ 若阈值取 0，浮点抖动就会误报
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("classificationAccuracy", 0.0));
        Map<String, Object> baseline = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);

        // 掉一条用例（27/30 → 26/30 = 0.8667）⇒ 不可解释 ⇒ 不该报
        Map<String, Object> oneCaseDown = intentMetrics(30, 0.8667, 0.9667, 0.9, 0.0333, 0.1);
        EvalBaselineComparator.Comparison one = EvalBaselineComparator.compareDetailed(
                oneCaseDown, baseline, noise);
        assertFalse(hasMetric(one, "classificationAccuracy"),
                "★ 一条用例的差异不可解释，不该判退化：" + one.degradations());

        // 掉两条用例（27/30 → 25/30 = 0.8333）⇒ 超了 ⇒ 该报
        Map<String, Object> twoCasesDown = intentMetrics(30, 0.8333, 0.9667, 0.9, 0.0333, 0.1);
        EvalBaselineComparator.Comparison two = EvalBaselineComparator.compareDetailed(
                twoCasesDown, baseline, noise);
        assertTrue(hasMetric(two, "classificationAccuracy"),
                "★ 掉两条用例就超了分辨率，该报：" + two.degradations());
    }

    @Test
    @DisplayName("★ 站84-09：★ 口径不一致（30 条 vs 14 条）⇒ 判失败，不许比")
    void mismatchedScaleIsRejected() {
        Map<String, Object> baseline = intentMetrics(14, 1.0, 1.0, 0.9286, 0.0, 0.0);
        Map<String, Object> current = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);

        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(Map.of()));

        assertFalse(comparison.sameScale(), "★ 两边用例数不同 ⇒ 口径不一致");
        assertTrue(hasMetric(comparison, EvalBaselineComparator.SCALE_METRIC),
                "★ 口径不一致必须进退化清单（门禁要因此失败）：" + comparison.degradations());
        assertTrue(comparison.degraded(), "★ 口径不一致 ⇒ 门禁必须失败");
    }

    @Test
    @DisplayName("★ 站84-10：★ 传错对象（把报告当指标对象）⇒ 「无法比较」⇒ 门禁必须失败")
    void wrongShapeIsRejected() {
        // 上一版把意图指标注册成 metrics.xxx，而脚本传的是剥了壳的指标对象
        // ⇒ 路径读不到 ⇒ 全部跳过 ⇒ 门禁永远说「没退化」。
        // ⇒ 现在必须显式失败。
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("metrics", intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1));
        Map<String, Object> current = new LinkedHashMap<>();
        current.put("metrics", intentMetrics(30, 0.8, 0.9667, 0.9, 0.0333, 0.1));

        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(Map.of()));

        assertEquals(0, comparison.comparedMetrics(), "★ 这种形状一个指标都读不到");
        assertTrue(hasMetric(comparison, EvalBaselineComparator.COMPARABLE_METRIC),
                "★ 必须报「无法比较」：" + comparison.degradations());
        assertTrue(comparison.degraded(), "★ 比不上 ⇒ 门禁必须失败，不能当通过");
    }

    @Test
    @DisplayName("★ 站84-11：★ 噪声表里的显式 0 是有效值（不是「没有这一项」）")
    void explicitZeroNoiseIsValid() {
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("classificationAccuracy", 0.0));
        assertEquals(0.0d, noise.of("classificationAccuracy"), 1e-9,
                "★ 显式的 0 必须读成 0，而不是「没有」");
        assertTrue(Double.isNaN(noise.of("misfireRate")),
                "★ 没有的指标才返回 NaN");
    }

    @Test
    @DisplayName("★ 站84-12：★ 口径指纹（意图 = 根 turns；派单 = treated/control.turns）")
    void turnCountsFingerprint() {
        assertEquals(Map.of("turns", 30),
                EvalBaselineComparator.turnCounts(intentMetrics(30, 0.9, 1.0, 1.0, 0.0, 0.0)));
        assertEquals(Map.of("treated.turns", 12, "control.turns", 12),
                EvalBaselineComparator.turnCounts(dispatchMetrics(12, 0.75, 0.92, 10000d)));
        assertEquals(0, EvalBaselineComparator.turnsOf(Map.of()), "★ 没有口径信息 ⇒ 0");
    }

    @Test
    @DisplayName("★ 站84-13：★ 两边形状不一致（只有一边有该指标）⇒ 判失败，不许静默跳过")
    void oneSidedMetricIsRejected() {
        Map<String, Object> baseline = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);
        baseline.remove("misfireRate");
        Map<String, Object> current = intentMetrics(30, 0.9, 0.9667, 0.9, 0.0333, 0.1);

        EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(Map.of()));

        assertTrue(hasMetric(comparison, "misfireRate"),
                "★ 只有一边有的指标必须显式报出来（跳过 = 这个指标从此不设防）："
                        + comparison.degradations());
        assertTrue(comparison.degraded(), "★ 形状不一致 ⇒ 门禁必须失败");
    }

    @Test
    @DisplayName("★ 站84-14：★ 成本噪声填了绝对值（阈值 >100%）⇒ 判失败并说明单位不一致")
    void costNoiseUnitMismatchIsRejected() {
        Map<String, Object> baseline = dispatchMetrics(12, 0.75, 0.92, 10000d);
        Map<String, Object> current = dispatchMetrics(12, 0.75, 0.92, 10000d);
        // 绝对毫秒差被填进了【相对】阈值 ⇒ 5953.5 倍 ⇒ 成本门禁静默失效
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noiseMap("treated.avgCostMs", 3969.0));

        EvalBaselineComparator.Comparison comparison =
                EvalBaselineComparator.compareDetailed(current, baseline, noise);

        assertTrue(hasMetric(comparison, "treated.avgCostMs"),
                "★ 单位不一致必须报出来：" + comparison.degradations());
        String verdict = comparison.degradations().stream()
                .filter(d -> d.metric().equals("treated.avgCostMs"))
                .findFirst().orElseThrow().verdict();
        assertTrue(verdict.contains("单位不一致"), "★ 结论里要说清是单位问题：" + verdict);
    }
}
