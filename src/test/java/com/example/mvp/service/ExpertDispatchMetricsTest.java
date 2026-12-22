package com.example.mvp.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 78：<b>派单评测的判分口径</b>。
 */
class ExpertDispatchMetricsTest {

    @Test
    @DisplayName("★ 站78-01：★ 用例集完整（每条都有问法、期望事实、是否该派单的判断）")
    void evalCasesAreComplete() {
        List<ExpertDispatchEvalCases.EvalCase> cases = ExpertDispatchEvalCases.all();
        assertTrue(cases.size() >= 10, "评测集太小，量不出东西：" + cases.size());
        for (ExpertDispatchEvalCases.EvalCase c : cases) {
            assertNotNull(c.id());
            assertFalse(c.text() == null || c.text().isBlank(), "用例缺问法：" + c.id());
            assertFalse(c.expectedFacts().isEmpty(), "用例缺期望事实：" + c.id());
            assertNotNull(c.note(), "用例缺判断理由：" + c.id());
            assertNotNull(ExpertDispatchEvalCases.byId(c.id()), "按 id 查不到：" + c.id());
        }
        // ★ 该派与不该派都要有，否则「派单准确率」没有意义
        long should = cases.stream().filter(ExpertDispatchEvalCases.EvalCase::shouldDispatch).count();
        assertTrue(should > 0, "评测集里没有一条『应该派单』的用例");
        assertTrue(should < cases.size(), "评测集里全是『应该派单』的用例");
    }

    @Test
    @DisplayName("★ 站78-02：答对判定 = 命中任一期望事实关键词")
    void matchesAnyExpectedFact() {
        List<String> facts = List.of("订单号", "退款原因");
        assertTrue(ExpertDispatchMetrics.matches("请提供订单号", facts));
        assertTrue(ExpertDispatchMetrics.matches("请说明退款原因", facts));
        assertFalse(ExpertDispatchMetrics.matches("天气不错", facts));
        assertFalse(ExpertDispatchMetrics.matches(null, facts));
        assertFalse(ExpertDispatchMetrics.matches("任意文本", List.of()));
    }

    @Test
    @DisplayName("★ 站79-05：★ rubric 口径：通过率（全命中）与覆盖率（连续）")
    void rubricMetrics() {
        List<ExpertDispatchMetrics.TurnFact> facts = List.of(
                // rubric 2 条全中 ⇒ 通过
                new ExpertDispatchMetrics.TurnFact("c1", true, true, true, 1000, 100, 3, 2, 2),
                // rubric 2 条中 1 条 ⇒ 没通过，但覆盖一半
                new ExpertDispatchMetrics.TurnFact("c2", true, false, true, 2000, 200, 4, 1, 2),
                // rubric 2 条全中
                new ExpertDispatchMetrics.TurnFact("c3", false, true, false, 500, 50, 2, 2, 2),
                // rubric 2 条全没中
                new ExpertDispatchMetrics.TurnFact("c4", false, false, false, 600, 60, 1, 0, 2));

        ExpertDispatchMetrics.Group g = ExpertDispatchMetrics.groupOf(facts);
        assertEquals(2, g.rubricPassed, "★ rubric 全命中的轮次");
        assertEquals(0.5d, g.rubricPassRate(), 1e-9, "★ rubric 通过率");
        assertEquals(5, g.rubricHits, "★ 命中的 rubric 条数合计");
        assertEquals(8, g.rubricTotal, "★ rubric 条数合计");
        assertEquals(0.625d, g.rubricCoverage(), 1e-9, "★ rubric 覆盖率 = 命中数 ÷ 总条数");
    }

    @Test
    @DisplayName("★ 站79-06：★ rubric 全命中才算通过；一条都没命中时不算通过")
    void rubricPassedRule() {
        ExpertDispatchMetrics.TurnFact all = new ExpertDispatchMetrics.TurnFact(
                "c", false, false, false, 1, 1, 0, 3, 3);
        ExpertDispatchMetrics.TurnFact part = new ExpertDispatchMetrics.TurnFact(
                "c", false, false, false, 1, 1, 0, 2, 3);
        ExpertDispatchMetrics.TurnFact none = new ExpertDispatchMetrics.TurnFact(
                "c", false, false, false, 1, 1, 0, 0, 3);
        assertTrue(all.rubricPassed(), "★ 全部命中才算通过");
        assertFalse(part.rubricPassed(), "★ 缺一条就不算通过");
        assertFalse(none.rubricPassed(), "★ 一条没中不算通过");
    }

    @Test
    @DisplayName("★ 站79-07：★ 每条用例都有 rubric，且问法里的订单号占位符可替换")
    void everyCaseHasRubricAndPlaceholderWorks() {
        for (ExpertDispatchEvalCases.EvalCase c : ExpertDispatchEvalCases.all()) {
            assertFalse(c.rubric().isEmpty(), "用例缺 rubric：" + c.id());
            // ⚠️ 不强求每条都 ≥2 条：有些问法只有一个可判事实（如「退货运费谁承担」）
        }
        // ★ 但【关键用例】必须有多条 —— 它们才是「答复更全」能被测出来的地方
        for (String key : List.of("refund-02", "refund-06")) {
            ExpertDispatchEvalCases.EvalCase c = ExpertDispatchEvalCases.byId(key);
            assertTrue(c.rubric().size() >= 2,
                    "★ 关键用例的 rubric 少于两条就退化成单点判定（测不出「更全」）：" + key);
        }
        ExpertDispatchEvalCases.EvalCase c = ExpertDispatchEvalCases.byId("refund-06");
        assertTrue(c.text().contains("{orderNo}"), "★ 用例问法应带订单号占位符：" + c.text());
        assertTrue(c.textWith("SO123").contains("SO123"), "★ 占位符应被替换");
        assertFalse(c.textWith("SO123").contains("{orderNo}"), "★ 替换后不该还有占位符");
    }

    @Test
    @DisplayName("★ 站78-05：★ 四个指标的口径（纯函数，离线可测）")
    void metricDefinitions() {
        List<ExpertDispatchMetrics.TurnFact> facts = List.of(
                // 派了、答对、该派
                new ExpertDispatchMetrics.TurnFact("c1", true, true, true, 1000, 100, 3, 2, 2),
                // 派了、没答对、该派
                new ExpertDispatchMetrics.TurnFact("c2", true, false, true, 2000, 200, 4, 1, 2),
                // 没派、答对、不该派
                new ExpertDispatchMetrics.TurnFact("c3", false, true, false, 500, 50, 2, 2, 2),
                // 没派、没答对、不该派
                new ExpertDispatchMetrics.TurnFact("c4", false, false, false, 600, 60, 1, 0, 2));

        ExpertDispatchMetrics.Group g = ExpertDispatchMetrics.groupOf(facts);
        assertEquals(4, g.turns, "★ 总轮次");
        assertEquals(2, g.dispatched, "★ 派单轮次");
        assertEquals(0.5d, g.dispatchRate(), 1e-9, "★ 派单率 = 派了 ÷ 总轮次");
        assertEquals(2, g.answered, "★ 答对轮次");
        assertEquals(0.5d, g.answerRate(), 1e-9, "★ 答对率 = 答对 ÷ 总轮次");
        assertEquals(0.5d, g.hitRate(), 1e-9, "★ 命中率 = 派了且答对 ÷ 派了");
        assertEquals(1025, g.avgCostMs(), "★ 平均耗时 = 总耗时 ÷ 总轮次");
        assertEquals(102, g.avgTokens(), "★ 平均 token = 总 token ÷ 总轮次");
        assertEquals(2.5d, g.avgToolCalls(), 1e-9);
    }

    @Test
    @DisplayName("★ 站78-06：★ 过度派单与漏派的计数（派单准确率的分子分母）")
    void overAndMissDispatch() {
        List<ExpertDispatchMetrics.TurnFact> facts = List.of(
                // 不该派却派了 ⇒ 过度派单
                new ExpertDispatchMetrics.TurnFact("c1", true, true, false, 100, 10, 1, 1, 1),
                // 该派却没派 ⇒ 漏派
                new ExpertDispatchMetrics.TurnFact("c2", false, true, true, 100, 10, 1, 1, 1),
                // 正确：不该派且没派
                new ExpertDispatchMetrics.TurnFact("c3", false, true, false, 100, 10, 1, 1, 1));

        ExpertDispatchMetrics.Group g = ExpertDispatchMetrics.groupOf(facts);
        assertEquals(1, g.overDispatch, "★ 过度派单计数");
        assertEquals(1, g.missDispatch, "★ 漏派计数");
        assertEquals(1.0d / 3.0d, g.dispatchAccuracy(), 1e-9,
                "★ 派单准确率 = （该派且派了 + 不该派且没派）÷ 总轮次");
    }

    @Test
    @DisplayName("站78-07：空样本不炸（分母为 0 时返回 0）")
    void emptyFactsAreSafe() {
        ExpertDispatchMetrics.Group g = ExpertDispatchMetrics.groupOf(List.of());
        assertEquals(0, g.turns);
        assertEquals(0d, g.answerRate(), 1e-9);
        assertEquals(0d, g.hitRate(), 1e-9);
        assertEquals(0d, g.dispatchAccuracy(), 1e-9);
    }

    @Test
    @DisplayName("站78-03：用例 id 查不到时返回 null（而不是抛异常）")
    void unknownCaseReturnsNull() {
        assertEquals(null, ExpertDispatchEvalCases.byId("no-such-case"));
    }
}
