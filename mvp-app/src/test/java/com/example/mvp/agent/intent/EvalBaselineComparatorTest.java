package com.example.mvp.agent.intent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 81：<b>评测基线对比（门禁）</b>的口径。
 */
class EvalBaselineComparatorTest {

    /** 造一份指标（treated / control 各一组）。 */
    private static Map<String, Object> metrics(double rubricTreated, double rubricControl,
                                               double answerTreated, double answerControl,
                                               double costTreated, double costControl,
                                               double dispatchRate) {
        Map<String, Object> treated = new LinkedHashMap<>();
        treated.put("rubricPassRate", rubricTreated);
        treated.put("answerRate", answerTreated);
        treated.put("avgCostMs", costTreated);
        treated.put("dispatchRate", dispatchRate);
        Map<String, Object> control = new LinkedHashMap<>();
        control.put("rubricPassRate", rubricControl);
        control.put("answerRate", answerControl);
        control.put("avgCostMs", costControl);
        control.put("dispatchRate", dispatchRate);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("treated", treated);
        root.put("control", control);
        return root;
    }

    @Test
    @DisplayName("★ 站81-01：★ 质量指标退化超阈值 ⇒ 判为退化")
    void qualityDegradationIsDetected() {
        Map<String, Object> baseline = metrics(0.75, 0.75, 0.92, 0.92, 10000, 10000, 0.25);
        // 退化 0.45 > 严格阈值 0.25 ⇒ 必报
        Map<String, Object> current = metrics(0.30, 0.75, 0.92, 0.92, 10000, 10000, 0.25);

        List<EvalBaselineComparator.Degradation> out =
                EvalBaselineComparator.compare(current, baseline);

        assertFalse(out.isEmpty(), "★ 质量掉了就该报");
        assertTrue(out.stream().anyMatch(d -> d.metric().equals("treated.rubricPassRate")),
                "★ 应指出是哪一项：" + out);
    }

    @Test
    @DisplayName("★ 站81-02：★ 小幅波动（在阈值内）⇒ 不判退化（否则门禁天天误报）")
    void smallFluctuationIsNotDegradation() {
        Map<String, Object> baseline = metrics(0.75, 0.75, 0.92, 0.92, 10000, 10000, 0.25);
        Map<String, Object> current = metrics(0.74, 0.75, 0.92, 0.92, 10100, 10000, 0.25);

        assertTrue(EvalBaselineComparator.compare(current, baseline).isEmpty(),
                "★ 阈值内的波动不该报");
    }

    @Test
    @DisplayName("★ 站81-07：★ 阈值分类不同（细判据噪声大 ⇒ 阈值大；粗判据噪声为 0 ⇒ 阈值小）")
    void thresholdsDifferByNoise() {
        assertTrue(EvalBaselineComparator.STRICT_QUALITY_THRESHOLD
                        > EvalBaselineComparator.LOOSE_QUALITY_THRESHOLD,
                "★ rubric 通过率的实测噪声（0.083~0.25）远大于答对率（0）⇒ 阈值必须更大");
        assertEquals(0.25d, EvalBaselineComparator.thresholdOf(
                EvalBaselineComparator.Kind.STRICT_QUALITY), 1e-9);
        assertEquals(0.09d, EvalBaselineComparator.thresholdOf(
                EvalBaselineComparator.Kind.LOOSE_QUALITY), 1e-9);
        assertEquals(0.30d, EvalBaselineComparator.thresholdOf(
                EvalBaselineComparator.Kind.COST), 1e-9);
    }

    @Test
    @DisplayName("★ 站81-08：★ 分辨率 = 一条用例占多少比例（12 条 ⇒ 8.3%）")
    void resolutionIsOneOverTurns() {
        assertEquals(1.0d / 12.0d, EvalBaselineComparator.resolution(12), 1e-9);
        assertEquals(0d, EvalBaselineComparator.resolution(0), 1e-9);
    }

    @Test
    @DisplayName("★ 站81-03：★ 成本上涨超阈值 ⇒ 判为退化")
    void costIncreaseIsDetected() {
        Map<String, Object> baseline = metrics(0.75, 0.75, 0.92, 0.92, 10000, 10000, 0.25);
        Map<String, Object> current = metrics(0.75, 0.75, 0.92, 0.92, 20000, 10000, 0.25);

        List<EvalBaselineComparator.Degradation> out =
                EvalBaselineComparator.compare(current, baseline);
        assertTrue(out.stream().anyMatch(d -> d.metric().equals("treated.avgCostMs")),
                "★ 成本涨了要报：" + out);
    }

    @Test
    @DisplayName("★ 站81-04：★ 派单率【不比】（波动主要来自开关，拿它当门禁会天天误报）")
    void dispatchRateIsNotCompared() {
        Map<String, Object> baseline = metrics(0.75, 0.75, 0.92, 0.92, 10000, 10000, 0.25);
        Map<String, Object> current = metrics(0.75, 0.75, 0.92, 0.92, 10000, 10000, 0.0);

        assertTrue(EvalBaselineComparator.compare(current, baseline).isEmpty(),
                "★ 派单率变化不该触发门禁");
    }

    @Test
    @DisplayName("站81-05：缺字段按「读不到」处理（不误报退化）")
    void missingFieldIsIgnored() {
        Map<String, Object> baseline = new LinkedHashMap<>();
        Map<String, Object> current = new LinkedHashMap<>();
        assertTrue(EvalBaselineComparator.compare(current, baseline).isEmpty());
    }

    @Test
    @DisplayName("站81-06：路径读取（a.b）")
    void readsNestedPath() {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("x", 1.5d);
        root.put("a", inner);
        assertEquals(1.5d, EvalBaselineComparator.read(root, "a.x"), 1e-9);
        assertTrue(Double.isNaN(EvalBaselineComparator.read(root, "a.y")));
    }
}
