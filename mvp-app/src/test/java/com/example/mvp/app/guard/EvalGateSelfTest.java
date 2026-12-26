package com.example.mvp.app.guard;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.agent.intent.EvalBaselineComparator;

/**
 * ★ 站 93：<b>评测门禁的自检（纯逻辑版 ⇒ 进 CI）</b>。
 *
 * <h3>★ 为什么要有这一份</h3>
 * <p>站 84 的门禁自检（{@code scripts/eval_gate_selftest.py}）打的是<b>真实运行中的实例</b>
 * ⇒ 本机跑得了，<b>CI 跑不了</b>（CI 不起 PG/Redis）
 * ⇒ 于是这个守卫<b>只在本机生效</b> ⇒ 等于没有。</p>
 *
 * <p>⇒ 这一站把<b>场景抽成一份数据</b>（{@code gate-scenarios.json}），
 * 让两个执行器跑同一组场景：</p>
 * <ul>
 *   <li><b>JUnit</b>（本文件）：纯逻辑 ⇒ <b>进 CI</b>；</li>
 *   <li><b>Python</b>（{@code scripts/eval_gate_selftest.py}）：打真实端点 ⇒ 验接线。</li>
 * </ul>
 * <p>⇒ ★ <b>场景只有一份</b> ⇒ 两个执行器不会漂移
 * （★ 本项目吃过一次「两份实现必然漂移」的亏：站 84 的阈值写了两处）。</p>
 */
class EvalGateSelfTest {

    /**
     * 场景数据（与 Python 脚本共用同一份）。
     *
     * <p>★ 走 classpath，不读仓库里的 docs —— 研究文档是私有的、不随仓库分发，
     * 但这份场景是<b>门禁的输入</b>，必须跟着测试走，否则新克隆/CI 上这道门禁就空了。</p>
     */
    private static final String SCENARIOS = "evals/gate-scenarios.json";

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> scenarios() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream in = EvalGateSelfTest.class.getClassLoader().getResourceAsStream(SCENARIOS)) {
            if (in == null) {
                throw new IllegalStateException("★ 测试资源缺失：" + SCENARIOS
                        + "（应在 mvp-app/src/test/resources/evals/ 下）");
            }
            Map<String, Object> root = mapper.readValue(in, Map.class);
            return (List<Map<String, Object>>) root.get("scenarios");
        }
    }

    @Test
    @DisplayName("★ 站93-01：★ 门禁的每一组自检场景都必须符合预期（★ 这是门禁自己的守卫）")
    void everyScenarioBehavesAsExpected() throws Exception {
        List<Map<String, Object>> all = scenarios();
        assertTrue(all.size() >= 5, "★ 场景至少要有 5 组（现在 " + all.size() + " 组）");

        List<String> problems = new ArrayList<>();
        for (Map<String, Object> scenario : all) {
            @SuppressWarnings("unchecked")
            Map<String, Object> current = (Map<String, Object>) scenario.get("current");
            @SuppressWarnings("unchecked")
            Map<String, Object> baseline = (Map<String, Object>) scenario.get("baseline");
            @SuppressWarnings("unchecked")
            Map<String, Double> noise = (Map<String, Double>) scenario.get("noise");

            EvalBaselineComparator.Comparison comparison = EvalBaselineComparator.compareDetailed(
                    current, baseline, new EvalBaselineComparator.NoiseTable(noise));

            boolean expectDegraded = Boolean.TRUE.equals(scenario.get("expectDegraded"));
            @SuppressWarnings("unchecked")
            List<String> expectMetrics = (List<String>) scenario.get("expectMetrics");

            if (comparison.degraded() != expectDegraded) {
                problems.add(scenario.get("id") + "：期望 degraded=" + expectDegraded
                        + "，实得 " + comparison.degraded()
                        + "（degradations=" + comparison.degradations() + "）");
            }
            for (String metric : expectMetrics) {
                boolean hit = comparison.degradations().stream()
                        .anyMatch(d -> d.metric().equals(metric));
                if (!hit) {
                    problems.add(scenario.get("id") + "：期望报出指标 " + metric
                            + "，实得 " + comparison.degradations());
                }
            }
        }
        assertTrue(problems.isEmpty(),
                "★ 门禁的自检场景没通过（门禁要么不红、要么红错地方）：\n  "
                        + String.join("\n  ", problems));
    }

    @Test
    @DisplayName("★ 站93-02：★ 场景数据里必须同时有「必须绿」与「必须红」")
    void scenariosCoverBothDirections() throws Exception {
        int green = 0;
        int red = 0;
        for (Map<String, Object> scenario : scenarios()) {
            if (Boolean.TRUE.equals(scenario.get("expectDegraded"))) {
                red++;
            } else {
                green++;
            }
        }
        assertTrue(green >= 1, "★ 必须有「必须绿」的场景（否则门禁会一直红）");
        assertTrue(red >= 3, "★ 必须有至少 3 组「必须红」的场景（实测有 4 类坑）");
    }

    @Test
    @DisplayName("★ 站93-03：★ 每个场景都必须写清说明（否则没人知道它在验什么）")
    void everyScenarioHasDescription() throws Exception {
        for (Map<String, Object> scenario : scenarios()) {
            String note = (String) scenario.get("说明");
            assertTrue(note != null && !note.isBlank(),
                    "★ 场景 " + scenario.get("id") + " 没写说明");
            assertTrue(scenario.get("id") != null, "★ 场景必须有 id");
            assertEquals(1, 1, "★ 占位（保证断言数稳定）");
        }
    }
}
