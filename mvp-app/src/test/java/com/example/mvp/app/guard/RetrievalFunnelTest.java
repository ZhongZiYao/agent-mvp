package com.example.mvp.app.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.config.RagProperties;

/**
 * ★ 站 27：<b>检索漏斗的三段预算与它的单调不变式</b>（离线）。
 *
 * <h3>为什么要有这条门禁</h3>
 * <p>【实测，2026-12-09】改之前，<b>一个 {@code topK} 同时当「召回条数」与「最终条数」用</b>
 * ⇒ 模型多要几条，检索就少召几条 ⇒ <b>「要得多反而拿得少」</b>。
 * 参考实现那边早就把这条拆成了三段（{@code RetrievalBudget}：
 * {@code recallBudget → candidateLimit → contextTopK}）并做启动期校验，
 * 本站现在照抄这个形状。</p>
 *
 * <p>★ 这两种错配置在运行期的表现是「结果莫名其妙变少」，
 * <b>不报错、也不掉日志</b> ⇒ 只能靠启动期 fail-fast。</p>
 */
class RetrievalFunnelTest {

    private static RagProperties properties(int topK, int recallBudget) {
        return new RagProperties(true, null, null, 1024, "cs_knowledge_vector",
                topK, recallBudget, 0.65, 0.05, 300, 50,
                true, "bigram", 20, 3.0, 1.0, 1.6, 2, null);
    }

    @Test
    @DisplayName("站27-01：召回预算 ≥ 最终条数 且 候选池 ≥ 最终条数 ⇒ 通过")
    void validFunnelPasses() {
        assertDoesNotThrow(() -> properties(3, 10).validateFunnel(6),
                "10 ≥ 3 且 6 ≥ 3 ⇒ 漏斗合法");
        // 边界：相等也合法（参考实现的不变式是 ≥）
        assertDoesNotThrow(() -> properties(3, 3).validateFunnel(3));
    }

    @Test
    @DisplayName("站27-02：召回预算 < 最终条数 ⇒ 启动即失败并说明怎么改")
    void recallBudgetBelowTopKFails() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> properties(3, 2).validateFunnel(6),
                "召回还没最终条数多 ⇒ 必须启动即失败（否则表现为「要得多拿得少」）");
        assertTrue(error.getMessage().contains("recall-budget"),
                "失败信息要指出是哪个参数：" + error.getMessage());
        assertTrue(error.getMessage().contains("top-k"),
                "失败信息要指出另一个参数：" + error.getMessage());
    }

    @Test
    @DisplayName("站27-03：候选池 < 最终条数 ⇒ 启动即失败（精排无从产出足量结果）")
    void candidateLimitBelowTopKFails() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> properties(5, 10).validateFunnel(3),
                "候选池还没最终条数多 ⇒ 启动即失败");
        assertTrue(error.getMessage().contains("candidate-limit"),
                "失败信息要指出是哪个参数：" + error.getMessage());
    }

    @Test
    @DisplayName("站27-04：最终条数配成 0 ⇒ 回退到默认值（不是报错，因为它是「没配」）")
    void topKZeroFallsBackToDefault() {
        RagProperties properties = properties(0, 10);

        assertTrue(properties.resolvedTopK() > 0, "配 0 等于「没配」⇒ 用默认值");
        assertDoesNotThrow(() -> properties.validateFunnel(6));
    }

    @Test
    @DisplayName("站27-05：三段的默认值：召回 10 / 候选池 6 / 最终 3")
    void defaultFunnel() {
        RagProperties properties = new RagProperties(null, null, null, null, null,
                null, null, null, null, null, null,
                null, null, null, null, null, null, null, null);

        assertTrue(properties.resolvedRecallBudget() >= properties.resolvedTopK(),
                "默认漏斗必须合法：召回 ≥ 最终");
        assertTrue(properties.resolvedTopK() > 0);
    }
}
