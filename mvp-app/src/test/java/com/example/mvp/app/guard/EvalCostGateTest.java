package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.agent.intent.EvalBaselineComparator;

/**
 * ★ 站 86：<b>成本口径进评测门禁</b>。
 *
 * <h3>它补的是哪个洞</h3>
 * <p>站 83 的核心结论是「按需收窄省 38.5% token、快 10%」，
 * 而这两个数字原本<b>只在 summary 里</b>、<b>不在 metrics 对象里</b>
 * ⇒ 评测门禁看不见它们 ⇒ <b>「token 悄悄涨回去」没有任何东西会报警</b>。</p>
 *
 * <p>⇒ 这一站把成本口径并进 metrics 对象，并注册进 {@link EvalBaselineComparator}。</p>
 *
 * <h3>⚠️ 成本是【相对】阈值</h3>
 * <p>⇒ 噪声表里这两个指标必须存<b>相对值</b>（涨了百分之几），
 * 否则阈值会变成几百倍 ⇒ 成本门禁静默失效（站 84 踩过的坑 ④）。</p>
 */
class EvalCostGateTest {

    /** 意图评测的指标对象（新形状：含成本口径）。 */
    private static Map<String, Object> metrics(int turns, double tokens, double costMs,
                                               double accuracy, double misfire) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("turns", turns);
        m.put("classificationAccuracy", accuracy);
        m.put("classifiedCoverage", 0.9667);
        m.put("ruleCoverage", 0.9);
        m.put("misfireRate", misfire);
        m.put("worseThanRuleRate", 0.1);
        m.put("avgTokens", tokens);
        m.put("avgCostMs", costMs);
        return m;
    }

    private static Map<String, Double> noise(String key, double value) {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static boolean has(EvalBaselineComparator.Comparison c, String metric) {
        return c.degradations().stream().anyMatch(d -> d.metric().equals(metric));
    }

    @Test
    @DisplayName("★ 站86-01：★ token 涨了要判退化（站 83 的结论要有人看门）")
    void tokenIncreaseIsDegradation() {
        Map<String, Object> baseline = metrics(30, 8000d, 8000d, 0.9, 0.0333);
        Map<String, Object> current = metrics(30, 12000d, 8000d, 0.9, 0.0333);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noise("avgTokens", 0.10));

        EvalBaselineComparator.Comparison c = EvalBaselineComparator.compareDetailed(
                current, baseline, noise);

        assertTrue(has(c, "avgTokens"),
                "★ token 从 8000 涨到 12000（+50%）⇒ 必须报退化：" + c.degradations());
    }

    @Test
    @DisplayName("★ 站86-02：★ token 涨得在噪声内 ⇒ 不报（门禁不能天天误报）")
    void smallTokenIncreaseIsNotDegradation() {
        Map<String, Object> baseline = metrics(30, 8000d, 8000d, 0.9, 0.0333);
        Map<String, Object> current = metrics(30, 8800d, 8000d, 0.9, 0.0333);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noise("avgTokens", 0.10));

        EvalBaselineComparator.Comparison c = EvalBaselineComparator.compareDetailed(
                current, baseline, noise);

        assertFalse(has(c, "avgTokens"),
                "★ +10%，噪声 10% ⇒ 阈值 = 10% × 1.5 = 15% ⇒ 不该报：" + c.degradations());
    }

    @Test
    @DisplayName("★ 站86-03：★ 成本阈值按【相对】口径算（阈值 = 噪声 × 1.5）")
    void costThresholdIsRelative() {
        Map<String, Object> baseline = metrics(30, 8000d, 10000d, 0.9, 0.0333);
        // +12%：噪声 10% ⇒ 阈值 15% ⇒ 不报（若阈值算成绝对值，8000 × 0.15 = 1200 就必报）
        Map<String, Object> current = metrics(30, 8960d, 10000d, 0.9, 0.0333);
        EvalBaselineComparator.NoiseTable noise = new EvalBaselineComparator.NoiseTable(
                noise("avgTokens", 0.10));

        EvalBaselineComparator.Comparison c = EvalBaselineComparator.compareDetailed(
                current, baseline, noise);

        assertFalse(has(c, "avgTokens"),
                "★ 成本阈值必须是相对口径：" + c.degradations());
    }

    @Test
    @DisplayName("★ 站86-05：★ 工具面暴露组数变多 ⇒ 判退化（「收窄开关被关掉」要被抓）")
    void moreExposedGroupsIsDegradation() {
        Map<String, Object> baseline = metrics(30, 8000d, 8000d, 0.9, 0.0333);
        baseline.put("avgGroups", 1.7667);
        Map<String, Object> current = metrics(30, 8000d, 8000d, 0.9, 0.0333);
        current.put("avgGroups", 3.0);

        EvalBaselineComparator.Comparison c = EvalBaselineComparator.compareDetailed(
                current, baseline, new EvalBaselineComparator.NoiseTable(Map.of()));

        assertTrue(has(c, "avgGroups"),
                "★ 暴露组数从 1.77 涨到 3.0（= 不收窄）⇒ 必须报：" + c.degradations());
    }

    @Test
    @DisplayName("★ 站86-04：★ 新旧基线形状不一致 ⇒ 判失败（不许拿旧报告当新基线）")
    void oldBaselineShapeIsRejected() {
        Map<String, Object> oldBaseline = metrics(30, 8000d, 8000d, 0.9, 0.0333);
        oldBaseline.remove("avgTokens");
        oldBaseline.remove("avgCostMs");
        Map<String, Object> current = metrics(30, 9000d, 9000d, 0.9, 0.0333);

        EvalBaselineComparator.Comparison c = EvalBaselineComparator.compareDetailed(
                current, oldBaseline, new EvalBaselineComparator.NoiseTable(Map.of()));

        assertTrue(has(c, "avgTokens"),
                "★ 旧报告没有成本字段 ⇒ 形状不一致 ⇒ 必须显式失败：" + c.degradations());
        assertTrue(c.degraded(), "★ 门禁必须失败");
    }
}
