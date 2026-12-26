package com.example.mvp.agent.intent;

import com.example.mvp.core.entity.TurnTraceDO;
import com.example.mvp.identity.mapper.ChatMessageMapper;
import com.example.mvp.core.mapper.TurnTraceMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * ★ 站 86：<b>成本口径必须出现在 metrics 对象里</b>。
 *
 * <h3>为什么钉这一条</h3>
 * <p>站 83 的核心结论是「按需收窄省 38.5% token、快 10%」，
 * 而这两个数字原本<b>只在 summary 里</b> ⇒ 评测门禁<b>看不见</b>
 * ⇒ 「token 悄悄涨回去」没有任何东西会报警。</p>
 *
 * <p>⇒ 这一站把成本口径并进 metrics 对象。
 * 而「并进去了」这件事本身必须被钉住 ——
 * 否则以后有人「顺手清理一下 metrics 对象」，门禁的成本监控就<b>静默失效</b>。</p>
 */
class IntentEvalCostMetricsTest {

    private static TurnTraceDO turn() {
        TurnTraceDO t = new TurnTraceDO();
        t.setRoutingSource("classifier");
        t.setRoutingIntent("refund");
        t.setRoutingGroups("base,refund");
        t.setRuleGroups("base,refund");
        t.setPromptTokens(100);
        t.setCompletionTokens(50);
        t.setCostMs(1000L);
        t.setToolCalls(2);
        return t;
    }

    @Test
    @DisplayName("★ 站86-06：★ metrics 对象里必须带着 token / 耗时 / 暴露组数 / 工具调用数")
    void metricsCarryCostFields() {
        TurnTraceMapper turnMapper = Mockito.mock(TurnTraceMapper.class);
        ChatMessageMapper messageMapper = Mockito.mock(ChatMessageMapper.class);
        Mockito.when(turnMapper.findBySession("s1")).thenReturn(List.of(turn()));
        Mockito.when(messageMapper.selectList(Mockito.any())).thenReturn(List.of());

        IntentEvalService service = new IntentEvalService(turnMapper, messageMapper);
        Map<String, Object> result = service.evaluate(
                List.of(new IntentEvalService.Sample("s1", "intent-01")));

        @SuppressWarnings("unchecked")
        Map<String, Object> metrics = (Map<String, Object>) result.get("metrics");
        assertNotNull(metrics, "★ metrics 必须存在");
        assertEquals(150L, metrics.get("avgTokens"), "★ token 必须进 metrics（门禁要靠它）");
        assertEquals(1000L, metrics.get("avgCostMs"), "★ 耗时必须进 metrics");
        assertEquals(2.0d, (Double) metrics.get("avgGroups"), 1e-9, "★ 暴露组数必须进 metrics");
        assertEquals(2.0d, (Double) metrics.get("avgTools"), 1e-9, "★ 工具调用数必须进 metrics");
        // 分类口径那几条不能被覆盖掉
        assertEquals(1.0d, (Double) metrics.get("classificationAccuracy"), 1e-9);
    }

    @Test
    @DisplayName("★ 站86-07：★ summary 与 metrics 里的成本口径必须一致（不能一处有一处没有）")
    void metricsAndSummaryAgree() {
        TurnTraceMapper turnMapper = Mockito.mock(TurnTraceMapper.class);
        ChatMessageMapper messageMapper = Mockito.mock(ChatMessageMapper.class);
        Mockito.when(turnMapper.findBySession("s1")).thenReturn(List.of(turn()));
        Mockito.when(messageMapper.selectList(Mockito.any())).thenReturn(List.of());

        IntentEvalService service = new IntentEvalService(turnMapper, messageMapper);
        Map<String, Object> result = service.evaluate(
                List.of(new IntentEvalService.Sample("s1", "intent-01")));

        @SuppressWarnings("unchecked")
        Map<String, Object> metrics = (Map<String, Object>) result.get("metrics");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.get("summary");
        assertEquals(summary.get("avgTokens"), metrics.get("avgTokens"));
        assertEquals(summary.get("avgCostMs"), metrics.get("avgCostMs"));
    }
}
