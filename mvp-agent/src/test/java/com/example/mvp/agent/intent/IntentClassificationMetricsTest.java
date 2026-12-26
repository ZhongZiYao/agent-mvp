package com.example.mvp.agent.intent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 82：<b>意图分类准确率指标</b>的口径。
 */
class IntentClassificationMetricsTest {

    private static IntentClassificationMetrics.IntentFact fact(String caseId, String classifiedIntent,
                                                              List<String> classifiedGroups,
                                                              List<String> ruleGroups,
                                                              String expectedIntent,
                                                              List<String> expectedGroups) {
        return new IntentClassificationMetrics.IntentFact(caseId, classifiedIntent, classifiedGroups,
                ruleGroups, expectedIntent, expectedGroups);
    }

    @Test
    @DisplayName("★ 站82-01：★ 分类准确率 / 规则覆盖 / 误伤率 三个数")
    void coreMetrics() {
        List<IntentClassificationMetrics.IntentFact> facts = List.of(
                // 判对、也给全了
                fact("c1", "refund", List.of("base", "refund"), List.of("base", "order", "refund"),
                        "refund", List.of("base", "refund")),
                // ★ 判错（判成 order）⇒ 误伤（没给 refund 组）
                fact("c2", "order", List.of("base", "order"), List.of("base", "order", "refund"),
                        "refund", List.of("base", "refund")),
                // 判对但漏了期望组的一部分
                fact("c3", "refund", List.of("base"), List.of("base", "refund"),
                        "refund", List.of("base", "refund")),
                // 降级（分类器没给结论）⇒ 不进分类口径
                fact("c4", null, null, List.of("base", "refund"),
                        "refund", List.of("base", "refund")));

        IntentClassificationMetrics.IntentMetrics m =
                IntentClassificationMetrics.groupOf(facts);

        assertEquals(4, m.turns, "★ 总轮次");
        assertEquals(3, m.classifiedTurns, "★ 分类器给出结论的轮次（降级不计入）");
        assertEquals(1, m.degradedTurns, "★ 降级轮次单独计");
        assertEquals(2, m.intentCorrect, "★ 判对的轮次");
        // ★ 分母是【分类器给出结论的轮次】= 3（降级那轮不进分类口径）
        assertEquals(2.0d / 3.0d, m.classificationAccuracy(), 1e-9, "★ 分类准确率");
        assertEquals(4, m.ruleCovers, "★ 规则全都给全了（默认三组 ⊇ 期望组）");
        assertEquals(1.0d, m.ruleCoverage(), 1e-9);
        // c1 给全了；c2 判成 order（丢了 refund 组）；c3 只给了 base ⇒ 只有 1 轮给全
        assertEquals(1, m.classifiedCovers, "★ 分类器只给全了 1 轮");
        assertEquals(1.0d / 3.0d, m.classifiedCoverage(), 1e-9);
        assertEquals(2.0d / 3.0d, m.misfireRate(), 1e-9, "★ 误伤率 = 1 − 分类覆盖");
        assertEquals(1, m.worseThanRule, "★ 分类错但规则对 ⇒ 分类器让事情变糟");
    }

    @Test
    @DisplayName("★ 站82-02：★ 「含」的语义（规则给得更多不算错）")
    void coverageUsesContainsNotEquals() {
        assertTrue(IntentClassificationMetrics.covers(List.of("base", "order", "refund"),
                List.of("base", "refund")), "★ 多给不算少给");
        assertFalse(IntentClassificationMetrics.covers(List.of("base"),
                List.of("base", "refund")), "★ 少给就是缺");
        assertTrue(IntentClassificationMetrics.covers(List.of(), List.of()), "★ 空期望 = 满足");
        assertFalse(IntentClassificationMetrics.covers(null, List.of("base")), "★ 没给 = 缺");
    }

    @Test
    @DisplayName("站82-03：解析逗号串")
    void parseGroups() {
        assertEquals(List.of("base", "order"), IntentClassificationMetrics.parseGroups("base, order"));
        assertTrue(IntentClassificationMetrics.parseGroups(null).isEmpty());
        assertTrue(IntentClassificationMetrics.parseGroups("  ").isEmpty());
    }

    @Test
    @DisplayName("★ 站82-04：★ 用例集完整（每条都有人工标注的期望意图与期望组）")
    void evalCasesAreComplete() {
        List<IntentEvalCases.IntentCase> cases = IntentEvalCases.all();
        assertTrue(cases.size() >= 10, "评测集太小：" + cases.size());
        for (IntentEvalCases.IntentCase c : cases) {
            assertNotNullText(c.id());
            assertNotNullText(c.text());
            assertNotNullText(c.expectedIntent());
            assertFalse(c.expectedGroups().isEmpty(), "用例缺期望组：" + c.id());
            assertNotNullText(c.note());
        }
    }

    private static void assertNotNullText(String value) {
        assertTrue(value != null && !value.isBlank(), "★ 有字段为空");
    }
}
